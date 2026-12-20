package com.documentviewer.persistence;

import com.documentviewer.domain.DocumentMetadata;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.documentviewer.domain.SearchResult;
import com.documentviewer.domain.SourceResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Repository
public class SearchSnapshotRepository {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public SearchSnapshotRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional
    public void save(SearchResult result) {
        jdbc.sql("""
                INSERT INTO search_snapshot (id, request_id, vin, status, searched_at, duration_ms, dossier)
                VALUES (:id, :requestId, :vin, :status, :searchedAt, :durationMs, CAST(:dossier AS jsonb))
                """)
                .param("id", result.searchId())
                .param("requestId", result.requestId())
                .param("vin", result.vin())
                .param("status", result.status().name())
                .param("searchedAt", utc(result.searchedAt()))
                .param("durationMs", result.durationMs())
                .param("dossier", dossierJson(result), Types.VARCHAR)
                .update();

        for (SourceResult source : result.sources()) {
            jdbc.sql("""
                    INSERT INTO source_result (search_id, source, status, error_code, document_count, duration_ms)
                    VALUES (:searchId, :source, :status, :errorCode, :documentCount, :durationMs)
                    """)
                    .param("searchId", result.searchId())
                    .param("source", source.source().name())
                    .param("status", source.status().name())
                    .param("errorCode", source.errorCode(), Types.VARCHAR)
                    .param("documentCount", source.documents().size())
                    .param("durationMs", source.durationMs())
                    .update();
        }

        for (DocumentMetadata document : result.documents()) {
            jdbc.sql("""
                    INSERT INTO document_snapshot (search_id, source, source_document_id, title, type, created_at)
                    VALUES (:searchId, :source, :sourceDocumentId, :title, :type, :createdAt)
                    """)
                    .param("searchId", result.searchId())
                    .param("source", document.source().name())
                    .param("sourceDocumentId", document.sourceDocumentId())
                    .param("title", document.title())
                    .param("type", document.type())
                    .param("createdAt", utc(document.createdAt()))
                    .update();
        }
    }

    private String dossierJson(SearchResult result) {
        if (result.dossier() == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(result.dossier());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize dossier", exception);
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
