package com.documentviewer.domain;

import java.time.Instant;

public record DocumentMetadata(
        String sourceDocumentId,
        Source source,
        String title,
        String type,
        Instant createdAt
) {
    public String id() {
        return source.name() + ":" + sourceDocumentId;
    }
}
