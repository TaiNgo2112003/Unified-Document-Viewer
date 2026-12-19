package com.documentviewer.domain;

import java.util.List;

public record SourceResult(
        Source source,
        SourceStatus status,
        String errorCode,
        long durationMs,
        List<DocumentMetadata> documents
) {
    public SourceResult {
        documents = List.copyOf(documents);
    }

    public static SourceResult success(Source source, long durationMs, List<DocumentMetadata> documents) {
        return new SourceResult(source, SourceStatus.SUCCESS, null, durationMs, documents);
    }

    public static SourceResult failure(Source source, SourceStatus status, String errorCode, long durationMs) {
        return new SourceResult(source, status, errorCode, durationMs, List.of());
    }

    public SourceResult withDocuments(List<DocumentMetadata> uniqueDocuments) {
        return new SourceResult(source, status, errorCode, durationMs, uniqueDocuments);
    }
}
