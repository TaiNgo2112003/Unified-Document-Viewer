package com.documentviewer.integration;

import com.documentviewer.config.UpstreamProperties;
import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.Source;
import com.documentviewer.domain.SourceResult;
import com.documentviewer.domain.SourceStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

@Component
public class UpstreamHttpClient {
    private static final Logger log = LoggerFactory.getLogger(UpstreamHttpClient.class);

    private final HttpClient client;
    private final UpstreamProperties properties;
    private final MeterRegistry metrics;

    public UpstreamHttpClient(HttpClient client, UpstreamProperties properties, MeterRegistry metrics) {
        this.client = client;
        this.properties = properties;
        this.metrics = metrics;
    }

    public CompletableFuture<SourceResult> fetch(
            Source source, URI uri, UUID requestId, Function<String, List<DocumentMetadata>> parse
    ) {
        long started = System.nanoTime();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(properties.requestTimeout())
                .header("Accept", "application/json")
                .header("X-Request-ID", requestId.toString())
                .GET()
                .build();

        CompletableFuture<HttpResponse<String>> transport =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString());

        // The independent deadline also covers consuming the response body and mapping the metadata.
        return transport.thenApply(response -> {
                    if (response.statusCode() != 200) {
                        return SourceResult.failure(source, SourceStatus.ERROR,
                                "UPSTREAM_HTTP_ERROR", elapsedMs(started));
                    }
                    return SourceResult.success(source, elapsedMs(started), parse.apply(response.body()));
                })
                .orTimeout(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .handle((result, failure) -> {
                    SourceResult completed = result;
                    if (failure != null) {
                        Throwable cause = unwrap(failure);
                        if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
                            transport.cancel(true);
                            completed = SourceResult.failure(source, SourceStatus.TIMEOUT,
                                    "UPSTREAM_TIMEOUT", elapsedMs(started));
                        } else if (cause instanceof UpstreamDocuments.InvalidResponseException) {
                            completed = SourceResult.failure(source, SourceStatus.ERROR,
                                    "UPSTREAM_INVALID_RESPONSE", elapsedMs(started));
                        } else {
                            completed = SourceResult.failure(source, SourceStatus.ERROR,
                                    "UPSTREAM_UNAVAILABLE", elapsedMs(started));
                        }
                    }
                    long duration = elapsedMs(started);
                    metrics.timer("document.source.duration",
                                    "source", source.name(), "status", completed.status().name())
                            .record(duration, TimeUnit.MILLISECONDS);
                    log.info("upstream_completed requestId={} source={} status={} durationMs={} documentCount={} errorCode={}",
                            requestId, source, completed.status(), duration,
                            completed.documents().size(), completed.errorCode());
                    return new SourceResult(completed.source(), completed.status(), completed.errorCode(),
                            duration, completed.documents());
                });
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
