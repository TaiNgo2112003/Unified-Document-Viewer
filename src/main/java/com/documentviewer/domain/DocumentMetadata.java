package com.documentviewer.domain;

import java.time.Instant;

public record DocumentMetadata(
        String sourceDocumentId,
        Source source,
        String title,
        String type,
        Instant createdAt,
        String reportedVin, String logicalKey, Integer revision, String contentSha256
) {
    public DocumentMetadata(String sourceDocumentId, Source source, String title, String type, Instant createdAt) {
        this(sourceDocumentId, source, title, type, createdAt, null, null, null, null);
    }

    public String id() {
        return source.name() + ":" + sourceDocumentId;
    }
}
