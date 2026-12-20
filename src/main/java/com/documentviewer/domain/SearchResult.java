package com.documentviewer.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SearchResult(
        UUID searchId,
        UUID requestId,
        String vin,
        Instant searchedAt,
        SearchStatus status,
        long durationMs,
        List<SourceResult> sources,
        List<DocumentMetadata> documents,
        DossierDetails dossier
) {
    public SearchResult {
        sources = List.copyOf(sources);
        documents = List.copyOf(documents);
    }

    public boolean allTimedOut() {
        return sources.stream().allMatch(source -> source.status() == SourceStatus.TIMEOUT);
    }
}
