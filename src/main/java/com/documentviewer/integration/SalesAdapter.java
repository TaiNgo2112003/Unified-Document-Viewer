package com.documentviewer.integration;

import com.documentviewer.config.UpstreamProperties;
import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.Source;
import com.documentviewer.domain.SourceResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.documentviewer.integration.UpstreamDocuments.requiredText;
import static com.documentviewer.integration.UpstreamDocuments.timestamp;

@Component
public class SalesAdapter {
    private final UpstreamHttpClient client;
    private final UpstreamProperties properties;
    private final ObjectMapper mapper;

    public SalesAdapter(UpstreamHttpClient client, UpstreamProperties properties, ObjectMapper mapper) {
        this.client = client;
        this.properties = properties;
        this.mapper = mapper;
    }

    public CompletableFuture<SourceResult> search(String vin, UUID requestId) {
        URI uri = properties.salesBaseUrl().resolve("/sales/vehicles/" + vin + "/documents");
        return client.fetch(Source.SALES, uri, requestId, this::parse);
    }

    private List<DocumentMetadata> parse(String body) {
        List<DocumentMetadata> documents = new ArrayList<>();
        for (JsonNode node : UpstreamDocuments.readArray(mapper, body, "documents")) {
            String type = switch (requiredText(node, "category")) {
                case "AGREEMENT" -> "SALES_AGREEMENT";
                case "INVOICE" -> "SALES_INVOICE";
                default -> "OTHER";
            };
            documents.add(new DocumentMetadata(requiredText(node, "documentId"), Source.SALES,
                    requiredText(node, "name"), type, timestamp(node, "uploadedAt"),
                    UpstreamDocuments.optionalText(node, "vin"), UpstreamDocuments.optionalText(node, "logicalKey"),
                    UpstreamDocuments.optionalRevision(node), UpstreamDocuments.optionalText(node, "contentSha256")));
        }
        return documents;
    }
}
