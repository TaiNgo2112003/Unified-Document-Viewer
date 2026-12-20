package com.documentviewer.application;

import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.DossierDetails;
import com.documentviewer.domain.RegistryResult;
import com.documentviewer.domain.SearchResult;
import com.documentviewer.domain.SearchStatus;
import com.documentviewer.domain.SourceResult;
import com.documentviewer.domain.SourceStatus;
import com.documentviewer.integration.SalesAdapter;
import com.documentviewer.integration.RegistryAdapter;
import com.documentviewer.integration.ServiceAdapter;
import com.documentviewer.persistence.SearchSnapshotRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@Service
public class DocumentAggregationService {
    private static final Logger log = LoggerFactory.getLogger(DocumentAggregationService.class);
    private static final Comparator<DocumentMetadata> DOCUMENT_ORDER =
            Comparator.comparing(DocumentMetadata::createdAt).reversed()
                    .thenComparing(DocumentMetadata::source)
                    .thenComparing(DocumentMetadata::sourceDocumentId);

    private final SalesAdapter sales;
    private final ServiceAdapter service;
    private final RegistryAdapter registry;
    private final DossierReconciler reconciler;
    private final SearchSnapshotRepository repository;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final Semaphore searchCapacity;

    public DocumentAggregationService(
            SalesAdapter sales, ServiceAdapter service, RegistryAdapter registry,
            DossierReconciler reconciler, SearchSnapshotRepository repository,
            Clock clock, MeterRegistry metrics, @Value("${app.search.max-concurrent:32}") int maxConcurrent
    ) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("Maximum concurrent searches must be positive.");
        }
        this.sales = sales;
        this.service = service;
        this.registry = registry;
        this.reconciler = reconciler;
        this.repository = repository;
        this.clock = clock;
        this.metrics = metrics;
        this.searchCapacity = new Semaphore(maxConcurrent);
    }

    public SearchResult search(String vin, UUID requestId) {
        return search(vin, requestId, false);
    }

    public SearchResult searchDossier(String vin, UUID requestId) {
        return search(vin, requestId, true);
    }

    private SearchResult search(String vin, UUID requestId, boolean includeRegistry) {
        long started = System.nanoTime();
        if (!searchCapacity.tryAcquire()) {
            recordSearch("SEARCH_BUSY", started);
            throw new SearchUnavailableException("SEARCH_BUSY", "Search capacity is temporarily exhausted.");
        }
        try {
            return aggregateAndPersist(vin, requestId, started, includeRegistry);
        } finally {
            searchCapacity.release();
        }
    }

    private SearchResult aggregateAndPersist(String vin, UUID requestId, long started, boolean includeRegistry) {
        Instant searchedAt = clock.instant();
        UUID searchId = UUID.randomUUID();

        CompletableFuture<SourceResult> salesResult = sales.search(vin, requestId);
        CompletableFuture<SourceResult> serviceResult = service.search(vin, requestId);
        // Every enabled call starts before any response is awaited.
        CompletableFuture<RegistryResult> registryResult = includeRegistry ? registry.search(vin, requestId) : null;
        List<SourceResult> sources;
        DossierDetails dossier = null;
        if (includeRegistry) {
            RegistryResult vehicle = registryResult.join();
            DossierReconciler.Reconciled reconciled = reconciler.reconcile(vin,
                    List.of(salesResult.join(), serviceResult.join(), vehicle.source()), vehicle.profile());
            sources = reconciled.sources();
            dossier = reconciled.dossier();
            metrics.counter("document.dossier.integrity", "status", dossier.integrityStatus()).increment();
        } else {
            sources = List.of(deduplicate(checkReportedVin(vin, salesResult.join())),
                    deduplicate(checkReportedVin(vin, serviceResult.join())));
        }

        List<DocumentMetadata> documents = sources.stream()
                .flatMap(source -> source.documents().stream())
                .sorted(DOCUMENT_ORDER)
                .toList();
        long successfulSources = sources.stream()
                .filter(source -> source.status() == SourceStatus.SUCCESS).count();
        SearchStatus status = successfulSources == sources.size() ? SearchStatus.COMPLETE
                : successfulSources == 0 ? SearchStatus.FAILED : SearchStatus.PARTIAL;
        SearchResult result = new SearchResult(searchId, requestId, vin, searchedAt,
                status, elapsedMs(started), sources, documents, dossier);
        for (SourceResult source : sources) {
            log.info("source_reconciled requestId={} source={} status={} documentCount={} errorCode={}",
                    requestId, source.source(), source.status(), source.documents().size(), source.errorCode());
        }

        try {
            repository.save(result);
        } catch (DataAccessException | TransactionException exception) {
            metrics.counter("document.persistence.failures").increment();
            recordSearch("PERSISTENCE_UNAVAILABLE", started);
            log.warn("snapshot_failed requestId={} searchId={} errorType={}",
                    requestId, searchId, exception.getClass().getSimpleName());
            throw new SearchUnavailableException("PERSISTENCE_UNAVAILABLE",
                    "Search results could not be saved. Please try again.");
        }
        recordSearch(status.name(), started);
        log.info("search_completed requestId={} searchId={} status={} documentCount={} durationMs={}",
                requestId, searchId, status, documents.size(), elapsedMs(started));
        return result;
    }

    private SourceResult checkReportedVin(String vin, SourceResult result) {
        if (result.documents().stream().anyMatch(document -> document.reportedVin() != null
                && !DossierReconciler.matchesVin(vin, document.reportedVin()))) {
            return SourceResult.failure(result.source(), SourceStatus.ERROR, "UPSTREAM_VIN_MISMATCH", result.durationMs());
        }
        return result;
    }

    private SourceResult deduplicate(SourceResult result) {
        Map<String, DocumentMetadata> unique = new LinkedHashMap<>();
        for (DocumentMetadata document : result.documents()) {
            DocumentMetadata existing = unique.putIfAbsent(document.sourceDocumentId(), document);
            if (existing != null) {
                metrics.counter("document.source.duplicates", "source", result.source().name()).increment();
                if (document.createdAt().isAfter(existing.createdAt())) {
                    unique.put(document.sourceDocumentId(), document);
                }
            }
        }
        return result.withDocuments(new ArrayList<>(unique.values()));
    }

    private void recordSearch(String status, long started) {
        metrics.timer("document.search.duration", "status", status)
                .record(elapsedMs(started), TimeUnit.MILLISECONDS);
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
