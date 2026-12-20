package com.documentviewer.integration;

import com.documentviewer.config.UpstreamProperties;
import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.DossierDetails;
import com.documentviewer.domain.RegistryResult;
import com.documentviewer.domain.Source;
import com.documentviewer.domain.SourceResult;
import com.documentviewer.domain.SourceStatus;
import com.documentviewer.domain.Vin;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.documentviewer.integration.UpstreamDocuments.InvalidResponseException;
import static com.documentviewer.integration.UpstreamDocuments.optionalRevision;
import static com.documentviewer.integration.UpstreamDocuments.optionalText;
import static com.documentviewer.integration.UpstreamDocuments.requiredText;
import static com.documentviewer.integration.UpstreamDocuments.timestamp;

@Component
public class RegistryAdapter {
    private final UpstreamHttpClient client;
    private final UpstreamProperties properties;
    private final ObjectMapper mapper;

    public RegistryAdapter(UpstreamHttpClient client, UpstreamProperties properties, ObjectMapper mapper) {
        this.client = client;
        this.properties = properties;
        this.mapper = mapper;
    }

    public CompletableFuture<RegistryResult> search(String vin, UUID requestId) {
        return client.fetchValue(Source.REGISTRY, properties.registryBaseUrl().resolve("/registry/vehicles/" + vin),
                requestId, this::parse).thenApply(outcome -> {
            if (outcome.status() != SourceStatus.SUCCESS) {
                return new RegistryResult(null, SourceResult.failure(Source.REGISTRY, outcome.status(),
                        outcome.errorCode(), outcome.durationMs()));
            }
            RegistryPayload payload = outcome.value();
            if (!vin.equals(payload.profile().vin())) {
                return new RegistryResult(null, SourceResult.failure(Source.REGISTRY, SourceStatus.ERROR,
                        "UPSTREAM_VIN_MISMATCH", outcome.durationMs()));
            }
            return new RegistryResult(payload.profile(),
                    SourceResult.success(Source.REGISTRY, outcome.durationMs(), payload.documents()));
        });
    }

    private RegistryPayload parse(String body) {
        try {
            JsonNode node = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (node == null || !node.isObject() || !node.path("year").isInt() || !node.path("documents").isArray()) {
                throw new InvalidResponseException();
            }
            String vin = Vin.normalize(requiredText(node, "vin"));
            int year = node.path("year").intValue();
            if (year < 1900 || year > 2100) {
                throw new InvalidResponseException();
            }
            String asset = requiredText(node, "modelAsset");
            if (!asset.equals("/models/concept-car.glb")) {
                throw new InvalidResponseException();
            }
            var profile = new DossierDetails.VehicleProfile(vin, requiredText(node, "make"),
                    requiredText(node, "model"), year, requiredText(node, "bodyStyle"), requiredText(node, "color"),
                    requiredText(node, "engine"), requiredText(node, "transmission"), requiredText(node, "drive"),
                    LocalDate.parse(requiredText(node, "manufacturedAt")).toString(), asset, specifications(node), photos(node));
            List<DocumentMetadata> documents = new ArrayList<>();
            for (JsonNode document : node.path("documents")) {
                documents.add(new DocumentMetadata(requiredText(document, "documentId"), Source.REGISTRY,
                        requiredText(document, "name"), factoryType(requiredText(document, "category")),
                        timestamp(document, "uploadedAt"), optionalText(document, "vin"), optionalText(document, "logicalKey"),
                        optionalRevision(document), optionalText(document, "contentSha256")));
            }
            return new RegistryPayload(profile, documents);
        } catch (IOException | Vin.InvalidVinException | DateTimeParseException exception) {
            throw new InvalidResponseException();
        }
    }

    private static List<DossierDetails.VehiclePhoto> photos(JsonNode node) {
        JsonNode input = node.get("photos");
        if (input == null) {
            return List.of();
        }
        if (!input.isArray()) {
            throw new InvalidResponseException();
        }
        Map<String, String> allowed = Map.of(
                "EXTERIOR", "/models/vehicle-exterior.png",
                "INTERIOR", "/models/vehicle-interior.png",
                "POWERTRAIN", "/models/vehicle-powertrain.png");
        Map<String, DossierDetails.VehiclePhoto> byCategory = new LinkedHashMap<>();
        for (JsonNode photo : input) {
            String category = requiredText(photo, "category");
            String url = requiredText(photo, "url");
            if (!url.equals(allowed.get(category)) || byCategory.containsKey(category)) {
                throw new InvalidResponseException();
            }
            byCategory.put(category, new DossierDetails.VehiclePhoto(category, url));
        }
        return List.of("EXTERIOR", "INTERIOR", "POWERTRAIN").stream()
                .filter(byCategory::containsKey)
                .map(byCategory::get)
                .toList();
    }

    private static String factoryType(String category) {
        return switch (category) {
            case "BUILD_CERTIFICATE" -> "FACTORY_BUILD_CERTIFICATE";
            case "CONFORMITY_CERTIFICATE" -> "FACTORY_CONFORMITY_CERTIFICATE";
            case "REGISTRATION" -> "FACTORY_REGISTRATION";
            default -> "OTHER";
        };
    }

    private static Map<String, String> specifications(JsonNode node) {
        Map<String, String> details = new LinkedHashMap<>();
        JsonNode specs = node.path("specifications");
        if (specs.isObject()) {
            specs.properties().forEach(field -> {
                if (field.getValue().isTextual()) {
                    details.put(field.getKey(), field.getValue().textValue());
                }
            });
        }
        return details;
    }

    private record RegistryPayload(DossierDetails.VehicleProfile profile, List<DocumentMetadata> documents) {
    }
}
