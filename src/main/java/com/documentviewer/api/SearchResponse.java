package com.documentviewer.api;

import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.SearchResult;
import com.documentviewer.domain.SearchStatus;
import com.documentviewer.domain.Source;
import com.documentviewer.domain.SourceStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SearchResponse(
        UUID searchId,
        UUID requestId,
        String vin,
        SearchStatus status,
        Instant searchedAt,
        List<SourceSummary> sources,
        List<DocumentResponse> documents
) {
    static SearchResponse from(SearchResult result) {
        return new SearchResponse(result.searchId(), result.requestId(), result.vin(),
                result.status(), result.searchedAt(),
                result.sources().stream()
                        .map(source -> new SourceSummary(source.source(), source.status(),
                                source.documents().size(), source.errorCode()))
                        .toList(),
                result.documents().stream().map(DocumentResponse::from).toList());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SourceSummary(Source source, SourceStatus status, int documentCount, String errorCode) {
    }

    public record DocumentResponse(
            String id, String sourceDocumentId, Source source, String title, String type, Instant createdAt
    ) {
        static DocumentResponse from(DocumentMetadata document) {
            return new DocumentResponse(document.id(), document.sourceDocumentId(), document.source(),
                    document.title(), document.type(), document.createdAt());
        }
    }
}
