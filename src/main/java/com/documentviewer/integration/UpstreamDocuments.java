package com.documentviewer.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

final class UpstreamDocuments {
    private UpstreamDocuments() {
    }

    static JsonNode readArray(ObjectMapper mapper, String body, String field) {
        try {
            JsonNode payload = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            JsonNode array = payload == null ? null : payload.get(field);
            if (array == null || !array.isArray()) {
                throw new InvalidResponseException();
            }
            return array;
        } catch (IOException exception) {
            throw new InvalidResponseException();
        }
    }

    static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank()
                ? value.textValue() : null;
    }

    static Integer optionalRevision(JsonNode node) {
        JsonNode value = node.get("revision");
        return value != null && value.isIntegralNumber() && value.canConvertToInt() && value.intValue() > 0
                ? value.intValue() : null;
    }

    static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new InvalidResponseException();
        }
        return value.textValue();
    }

    static Instant timestamp(JsonNode node, String field) {
        try {
            return OffsetDateTime.parse(requiredText(node, field)).toInstant();
        } catch (DateTimeParseException exception) {
            throw new InvalidResponseException();
        }
    }

    static final class InvalidResponseException extends RuntimeException {
    }
}
