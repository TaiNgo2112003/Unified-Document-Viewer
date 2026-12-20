package com.documentviewer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Public contract tests for the three-system dossier. Fixtures explicitly
 * exercise contradictory identities and reported document revision metadata.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class DossierIntegrationTest {
    private static final String VIN = "TEST1234567890123";
    private static final String OTHER_VIN = "TEST1234567890124";
    private static final String DIGEST_A = "a".repeat(64);
    private static final String DIGEST_B = "b".repeat(64);
    private static final String DIGEST_C = "c".repeat(64);
    private static final String KEY = "delivery-certificate";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final Stub SALES = new Stub();
    private static final Stub SERVICE = new Stub();
    private static final Stub REGISTRY = new Stub();

    @Container
    static final PostgreSQLContainer<?> DATABASE =
            new PostgreSQLContainer<>("postgres:16.11-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
        registry.add("app.upstreams.sales-base-url", SALES::baseUrl);
        registry.add("app.upstreams.service-base-url", SERVICE::baseUrl);
        registry.add("app.upstreams.registry-base-url", REGISTRY::baseUrl);
        registry.add("app.upstreams.request-timeout", () -> "1500ms");
        registry.add("app.upstreams.connect-timeout", () -> "500ms");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void resetFixtures() {
        jdbc.execute("TRUNCATE document_snapshot, source_result, search_snapshot");
        SALES.reset(salesPayload());
        SERVICE.reset(servicePayload());
        REGISTRY.reset(registryPayload(VIN).toString());
    }

    @AfterAll
    static void closeMocks() {
        SALES.close();
        SERVICE.close();
        REGISTRY.close();
        CLIENT.close();
    }

    @Test
    void combinesFactoryIdentityAndMatchingVersionsFromAllThreeSources() throws Exception {
        SALES.respond(200, salesPayload(salesDocument("D-1", " test1234567890123 ", KEY, 1, DIGEST_A)));
        SERVICE.respond(200, servicePayload(serviceDocument("S-1", VIN, KEY, 1, DIGEST_A.toUpperCase())));
        REGISTRY.respond(200, registryPayload(VIN,
                factoryDocument("R-1", VIN, KEY, 1, DIGEST_A)).toString());

        var response = search("%20test1234567890123%20", "dossier");

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        assertThat(response.body().path("vehicle").path("vin").asText()).isEqualTo(VIN);
        var vehicle = response.body().path("vehicle");
        assertThat(vehicle.path("make").asText()).isEqualTo("Synthetic Motors");
        assertThat(vehicle.path("model").asText()).isEqualTo("Concept One");
        assertThat(vehicle.path("year").asInt()).isEqualTo(2025);
        assertThat(vehicle.path("bodyStyle").asText()).isEqualTo("Coupe");
        assertThat(vehicle.path("color").asText()).isEqualTo("Silver");
        assertThat(vehicle.path("engine").asText()).isEqualTo("Electric");
        assertThat(vehicle.path("transmission").asText()).isEqualTo("Single speed");
        assertThat(vehicle.path("drive").asText()).isEqualTo("AWD");
        assertThat(vehicle.path("manufacturedAt").asText()).isEqualTo("2025-01-15");
        assertThat(vehicle.path("modelAsset").asText()).isEqualTo("/models/concept-car.glb");
        assertThat(documentIds(response)).containsExactlyInAnyOrder("SALES:D-1", "SERVICE:S-1", "REGISTRY:R-1");
        assertThat(response.body().path("issues").size()).isZero();
        assertThat(response.body().path("groups").size()).isEqualTo(1);
        var group = group(response, KEY);
        assertThat(group.path("status").asText()).isEqualTo("MATCHED");
        assertThat(group.path("versions").size()).isEqualTo(1);
        assertThat(strings(version(group, 1, DIGEST_A).path("documentIds")))
                .containsExactlyInAnyOrder("SALES:D-1", "SERVICE:S-1", "REGISTRY:R-1");
        assertSource(response, "SALES", "SUCCESS", 1, null);
        assertSource(response, "SERVICE", "SUCCESS", 1, null);
        assertSource(response, "REGISTRY", "SUCCESS", 1, null);
        assertThreeRequests(response);
        assertSnapshot(response);
    }

    @Test
    void startsAllThreeHttpRequestsBeforeAnyUpstreamReplies() throws Exception {
        CountDownLatch allArrived = new CountDownLatch(3);
        SALES.afterBarrier(salesPayload(), allArrived);
        SERVICE.afterBarrier(servicePayload(), allArrived);
        REGISTRY.afterBarrier(registryPayload(VIN).toString(), allArrived);

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        assertThat(allArrived.getCount()).isZero();
        assertThreeRequests(response);
        assertSnapshot(response);
    }

    @Test
    void quarantinesForeignAndMissingVinDocumentsWithoutLeakingMetadata() throws Exception {
        SALES.respond(200, salesPayload(
                salesDocument("GOOD", VIN, "valid-sales", 1, DIGEST_A),
                salesDocument("SECRET-SALE-1", OTHER_VIN, "SECRET-KEY-1", 1, DIGEST_B),
                salesDocument("SECRET-SALE-2", OTHER_VIN, "SECRET-KEY-2", 1, DIGEST_B),
                salesDocument("SECRET-MISSING", null, "SECRET-KEY-3", 1, DIGEST_B)));
        SERVICE.respond(200, servicePayload(
                serviceDocument("GOOD", VIN, "valid-service", 1, DIGEST_A),
                serviceDocument("SECRET-SERVICE", OTHER_VIN, "SECRET-KEY-4", 1, DIGEST_B)));
        REGISTRY.respond(200, registryPayload(VIN,
                factoryDocument("GOOD", VIN, "valid-registry", 1, DIGEST_A),
                factoryDocument("SECRET-REGISTRY", OTHER_VIN, "SECRET-KEY-5", 1, DIGEST_C)).toString());

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "REVIEW_REQUIRED");
        assertThat(documentIds(response)).containsExactlyInAnyOrder("SALES:GOOD", "SERVICE:GOOD", "REGISTRY:GOOD");
        assertIssue(response, "VIN_MISMATCH", "SALES", 2);
        assertIssue(response, "VIN_MISSING", "SALES", 1);
        assertIssue(response, "VIN_MISMATCH", "SERVICE", 1);
        assertIssue(response, "VIN_MISMATCH", "REGISTRY", 1);
        assertSource(response, "SALES", "SUCCESS", 1, null);
        assertSource(response, "SERVICE", "SUCCESS", 1, null);
        assertSource(response, "REGISTRY", "SUCCESS", 1, null);
        assertThat(response.body().toString()).doesNotContain("SECRET", OTHER_VIN);
        assertThat(response.body().path("groups").size()).isEqualTo(3);
        assertSnapshot(response);
        assertThat(count("document_snapshot")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT dossier::text FROM search_snapshot", String.class))
                .doesNotContain("SECRET", OTHER_VIN);
    }

    @Test
    void preservesOlderVersionAndBothConflictingLatestVariants() throws Exception {
        SALES.respond(200, salesPayload(
                salesDocument("OLDER", VIN, KEY, 1, DIGEST_A),
                salesDocument("LATEST-A", VIN, KEY, 2, DIGEST_B)));
        SERVICE.respond(200, servicePayload(
                serviceDocument("LATEST-B", VIN, KEY, 2, DIGEST_C)));
        REGISTRY.respond(200, registryPayload(VIN,
                factoryDocument("OLDEST-COPY", VIN, KEY, 1, DIGEST_A),
                factoryDocument("LATEST-A-COPY", VIN, KEY, 2, DIGEST_B)).toString());

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "REVIEW_REQUIRED");
        assertThat(documentIds(response)).hasSize(5);
        assertThat(response.body().path("groups").size()).isEqualTo(1);
        var group = group(response, KEY);
        assertThat(group.path("status").asText()).isEqualTo("CONFLICT");
        assertIssue(response, "REVISION_CONFLICT", null, 1);
        assertThat(group.path("versions").size()).isEqualTo(3);
        assertThat(strings(version(group, 1, DIGEST_A).path("documentIds")))
                .containsExactlyInAnyOrder("SALES:OLDER", "REGISTRY:OLDEST-COPY");
        assertThat(strings(version(group, 2, DIGEST_B).path("documentIds")))
                .containsExactlyInAnyOrder("SALES:LATEST-A", "REGISTRY:LATEST-A-COPY");
        assertThat(strings(version(group, 2, DIGEST_C).path("documentIds")))
                .containsExactly("SERVICE:LATEST-B");
        assertSnapshot(response);
    }

    @Test
    void sameDigestAcrossDifferentRevisionsRemainsSeparateVersionsWithoutConflict() throws Exception {
        SALES.respond(200, salesPayload(salesDocument("REV1", VIN, KEY, 1, DIGEST_A)));
        SERVICE.respond(200, servicePayload(serviceDocument("REV2", VIN, KEY, 2, DIGEST_A)));

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        var group = group(response, KEY);
        assertThat(group.path("status").asText()).isEqualTo("SINGLE");
        assertThat(group.path("versions").size()).isEqualTo(2);
        assertThat(strings(version(group, 1, DIGEST_A).path("documentIds"))).containsExactly("SALES:REV1");
        assertThat(strings(version(group, 2, DIGEST_A).path("documentIds"))).containsExactly("SERVICE:REV2");
        assertSnapshot(response);
    }

    @Test
    void equivalentDigestSpellingInDuplicateSourceIdKeepsNewestCopyWithoutFalseConflict() throws Exception {
        var first = salesDocument("DUPLICATE", VIN, KEY, 1, DIGEST_A);
        first.put("name", "Previous metadata");
        var newer = salesDocument("DUPLICATE", VIN, KEY, 1, DIGEST_A.toUpperCase());
        newer.put("name", "Current metadata");
        newer.put("uploadedAt", "2025-01-17T08:00:00Z");
        SALES.respond(200, salesPayload(first, newer));

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        assertThat(documentIds(response)).containsExactly("SALES:DUPLICATE");
        assertThat(response.body().path("documents").get(0).path("title").asText()).isEqualTo("Current metadata");
        assertThat(strings(version(group(response, KEY), 1, DIGEST_A).path("documentIds")))
                .containsExactly("SALES:DUPLICATE");
        assertThat(response.body().path("issues").size()).isZero();
        assertSnapshot(response);
    }

    @Test
    void conflictingLinkageUnderSameSourceIdQuarantinesItsCopiesBeforePersistence() throws Exception {
        SALES.respond(200, salesPayload(
                salesDocument("SECRET-DUP", VIN, KEY, 1, DIGEST_A),
                salesDocument("SECRET-DUP", VIN, KEY, 1, DIGEST_B),
                salesDocument("GOOD", VIN, KEY, 1, DIGEST_A)));

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "REVIEW_REQUIRED");
        assertThat(documentIds(response)).containsExactly("SALES:GOOD");
        assertIssue(response, "SOURCE_ID_COLLISION", "SALES", 1);
        assertThat(response.body().toString()).doesNotContain("SECRET-DUP");
        assertSource(response, "SALES", "SUCCESS", 1, null);
        assertSnapshot(response);
    }

    @Test
    void missingOrMalformedLinkageRemainsUnlinkedWithoutLosingMatchingVinDocuments() throws Exception {
        var wrongRevisionType = salesDocument("REVTYPE", VIN, KEY, 1, DIGEST_A);
        wrongRevisionType.put("revision", "1");
        SALES.respond(200, salesPayload(
                salesDocument("MISSING", VIN, null, null, null),
                salesDocument("ZEROREV", VIN, KEY, 0, DIGEST_A),
                wrongRevisionType));
        SERVICE.respond(200, servicePayload(
                serviceDocument("DIGEST", VIN, KEY, 1, "short"),
                serviceDocument("KEY", VIN, " ", 1, DIGEST_A)));
        REGISTRY.respond(200, registryPayload(VIN,
                factoryDocument("NONHEX", VIN, KEY, 1, "z".repeat(64))).toString());

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "UNVERIFIED");
        assertThat(documentIds(response)).hasSize(6);
        assertThat(response.body().path("groups").size()).isEqualTo(6);
        for (String id : documentIds(response)) {
            var group = group(response, id);
            assertThat(group.path("status").asText()).isEqualTo("UNLINKED");
            assertThat(group.path("versions").size()).isEqualTo(1);
            assertThat(strings(group.path("versions").get(0).path("documentIds"))).containsExactly(id);
            assertThat(group.path("versions").get(0).path("contentSha256").asText(null)).isNull();
        }
        assertIssue(response, "UNLINKED_DOCUMENT", "SALES", 3);
        assertIssue(response, "UNLINKED_DOCUMENT", "SERVICE", 2);
        assertIssue(response, "UNLINKED_DOCUMENT", "REGISTRY", 1);
        assertSource(response, "SALES", "SUCCESS", 3, null);
        assertSource(response, "SERVICE", "SUCCESS", 2, null);
        assertSource(response, "REGISTRY", "SUCCESS", 1, null);
        assertSnapshot(response);
    }

    @Test
    void contradictoryFactoryVinInvalidatesEntireRegistryIncludingItsDocuments() throws Exception {
        SALES.respond(200, salesPayload(salesDocument("GOOD", VIN, KEY, 1, DIGEST_A)));
        var registry = registryPayload(OTHER_VIN,
                factoryDocument("SECRET-FACTORY", VIN, KEY, 1, DIGEST_A));
        registry.put("make", "SECRET-MAKE");
        REGISTRY.respond(200, registry.toString());

        var response = dossier();

        assertDossier(response, 200, "PARTIAL", "REVIEW_REQUIRED");
        assertNoVehicle(response);
        assertThat(documentIds(response)).containsExactly("SALES:GOOD");
        assertSource(response, "REGISTRY", "ERROR", 0, "UPSTREAM_VIN_MISMATCH");
        assertIssue(response, "VIN_MISMATCH", "REGISTRY", 1);
        assertThat(response.body().toString()).doesNotContain("SECRET", OTHER_VIN);
        assertSnapshot(response);
        assertThat(jdbc.queryForObject("SELECT dossier::text FROM search_snapshot", String.class))
                .doesNotContain("SECRET", OTHER_VIN);
    }

    @Test
    void registryOutageUsesFreshUnverifiedSnapshotInsteadOfStaleFactoryProfile() throws Exception {
        SALES.respond(200, salesPayload(salesDocument("GOOD", VIN, KEY, 1, DIGEST_A)));
        var healthy = dossier();
        assertDossier(healthy, 200, "COMPLETE", "VERIFIED");
        assertThat(healthy.body().path("vehicle").isObject()).isTrue();
        REGISTRY.respond(503, "SECRET-REGISTRY-ERROR");

        var unavailable = dossier();

        assertDossier(unavailable, 200, "PARTIAL", "UNVERIFIED");
        assertNoVehicle(unavailable);
        assertThat(documentIds(unavailable)).containsExactly("SALES:GOOD");
        assertSource(unavailable, "REGISTRY", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertThat(unavailable.body().toString()).doesNotContain("SECRET-REGISTRY-ERROR");
        assertThat(count("search_snapshot")).isEqualTo(2);
        assertSnapshot(healthy);
        assertSnapshot(unavailable);
    }

    @Test
    void registryTimeoutPreservesConflictsAndReviewTakesPrecedenceOverUnverified() throws Exception {
        SALES.respond(200, salesPayload(salesDocument("A", VIN, KEY, 1, DIGEST_A)));
        SERVICE.respond(200, servicePayload(serviceDocument("B", VIN, KEY, 1, DIGEST_B)));
        CountDownLatch release = new CountDownLatch(1);
        REGISTRY.delayed(registryPayload(VIN).toString(), release);
        try {
            var response = dossier();

            assertDossier(response, 200, "PARTIAL", "REVIEW_REQUIRED");
            assertNoVehicle(response);
            assertSource(response, "REGISTRY", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertThat(group(response, KEY).path("status").asText()).isEqualTo("CONFLICT");
            assertThat(documentIds(response)).hasSize(2);
            assertThreeRequests(response);
            assertSnapshot(response);
        } finally {
            release.countDown();
        }
    }

    @Test
    void invalidRegistryModelReferenceDoesNotReachClient() throws Exception {
        var registry = registryPayload(VIN);
        registry.put("modelAsset", "https://example.invalid/SECRET-model.glb");
        REGISTRY.respond(200, registry.toString());

        var response = dossier();

        assertDossier(response, 200, "PARTIAL", "UNVERIFIED");
        assertNoVehicle(response);
        assertSource(response, "REGISTRY", "ERROR", 0, "UPSTREAM_INVALID_RESPONSE");
        assertThat(response.body().toString()).doesNotContain("SECRET", "https://example.invalid");
        assertSnapshot(response);
    }

    @Test
    void vehiclePhotosFollowCanonicalOrderAndArePersistedWithFactoryProfile() throws Exception {
        var registry = registryPayload(VIN);
        registry.set("photos", JSON.readTree("""
                [
                  {"category":"POWERTRAIN","url":"/models/vehicle-powertrain.png"},
                  {"category":"EXTERIOR","url":"/models/vehicle-exterior.png"},
                  {"category":"INTERIOR","url":"/models/vehicle-interior.png"}
                ]
                """));
        REGISTRY.respond(200, registry.toString());

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        var vehicle = response.body().path("vehicle");
        assertThat(vehicle.path("photos")).isEqualTo(JSON.readTree("""
                [
                  {"category":"EXTERIOR","url":"/models/vehicle-exterior.png"},
                  {"category":"INTERIOR","url":"/models/vehicle-interior.png"},
                  {"category":"POWERTRAIN","url":"/models/vehicle-powertrain.png"}
                ]
                """));
        assertThat(vehicle.path("modelAsset").asText()).isEqualTo("/models/concept-car.glb");
        assertSource(response, "REGISTRY", "SUCCESS", 0, null);
        assertSnapshot(response);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void registryWithoutPhotosRemainsBackwardCompatibleWithEmptyGallery(boolean explicitEmpty) throws Exception {
        if (explicitEmpty) {
            var registry = registryPayload(VIN);
            registry.putArray("photos");
            REGISTRY.respond(200, registry.toString());
        }
        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        var vehicle = response.body().path("vehicle");
        assertThat(vehicle.path("photos").isArray()).isTrue();
        assertThat(vehicle.path("photos").size()).isZero();
        assertThat(vehicle.path("modelAsset").asText()).isEqualTo("/models/concept-car.glb");
        assertSnapshot(response);
    }

    @Test
    void registryWithPhotoSubsetKeepsOnlyAvailableCategoriesInCanonicalOrder() throws Exception {
        var registry = registryPayload(VIN);
        registry.set("photos", JSON.readTree("""
                [
                  {"category":"POWERTRAIN","url":"/models/vehicle-powertrain.png"},
                  {"category":"INTERIOR","url":"/models/vehicle-interior.png"}
                ]
                """));
        REGISTRY.respond(200, registry.toString());

        var response = dossier();

        assertDossier(response, 200, "COMPLETE", "VERIFIED");
        assertThat(response.body().path("vehicle").path("photos")).isEqualTo(JSON.readTree("""
                [
                  {"category":"INTERIOR","url":"/models/vehicle-interior.png"},
                  {"category":"POWERTRAIN","url":"/models/vehicle-powertrain.png"}
                ]
                """));
        assertSnapshot(response);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            """
            [{"category":"EXTERIOR","url":"https://example.invalid/SECRET-exterior.png"}]
            """,
            """
            [{"category":"EXTERIOR","url":"/models/vehicle-interior.png"}]
            """,
            """
            [{"category":"EXTERIOR","url":"/models/vehicle-exterior.png"},
             {"category":"EXTERIOR","url":"/models/vehicle-exterior.png"}]
            """,
            """
            [{"category":"CABIN","url":"/models/vehicle-interior.png"}]
            """,
            """
            [{"category":"POWERTRAIN","url":"/models/vehicle-powertrain.png?SECRET=true"}]
            """,
            """
            [{"category":"INTERIOR","url":null}]
            """,
            """
            {"category":"INTERIOR","url":"/models/vehicle-interior.png"}
            """,
            "null"
    })
    void rejectsEntireRegistryResponseContainingInvalidOrDuplicatePhotoReference(String photos) throws Exception {
        SALES.respond(200, salesPayload(salesDocument("HEALTHY", VIN, KEY, 1, DIGEST_A)));
        var registry = registryPayload(VIN, factoryDocument("SECRET-REGISTRY", VIN, KEY, 1, DIGEST_A));
        registry.set("photos", JSON.readTree(photos));
        REGISTRY.respond(200, registry.toString());

        var response = dossier();

        assertDossier(response, 200, "PARTIAL", "UNVERIFIED");
        assertNoVehicle(response);
        assertSource(response, "REGISTRY", "ERROR", 0, "UPSTREAM_INVALID_RESPONSE");
        assertSource(response, "SALES", "SUCCESS", 1, null);
        assertThat(documentIds(response)).containsExactly("SALES:HEALTHY");
        assertThat(response.body().toString()).doesNotContain("SECRET", "https://example.invalid");
        assertSnapshot(response);
    }

    @Test
    void threeHttpFailuresReturnFailedDossierWithSourcesAndSnapshot() throws Exception {
        SALES.respond(500, "error");
        SERVICE.respond(503, "error");
        REGISTRY.respond(502, "error");

        var response = dossier();

        assertDossier(response, 502, "FAILED", "UNVERIFIED");
        assertNoVehicle(response);
        assertThat(documentIds(response)).isEmpty();
        assertSource(response, "SALES", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertSource(response, "SERVICE", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertSource(response, "REGISTRY", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertThreeRequests(response);
        assertSnapshot(response);
    }

    @Test
    void threeTimeoutsReturn504WithAllSourceStatusesPersisted() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        SALES.delayed(salesPayload(), release);
        SERVICE.delayed(servicePayload(), release);
        REGISTRY.delayed(registryPayload(VIN).toString(), release);
        try {
            var response = dossier();

            assertDossier(response, 504, "FAILED", "UNVERIFIED");
            assertSource(response, "SALES", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertSource(response, "SERVICE", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertSource(response, "REGISTRY", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertThreeRequests(response);
            assertSnapshot(response);
        } finally {
            release.countDown();
        }
    }

    @Test
    void invalidDossierVinMakesNoUpstreamCallsAndDoesNotPersist() throws Exception {
        var response = search("INVALID", "dossier");

        assertThat(response.httpStatus()).isEqualTo(400);
        assertThat(response.body().path("code").asText()).isEqualTo("INVALID_VIN");
        assertThat(SALES.requests()).isEmpty();
        assertThat(SERVICE.requests()).isEmpty();
        assertThat(REGISTRY.requests()).isEmpty();
        assertThat(count("search_snapshot")).isZero();
    }

    @Test
    void legacySearchStillAcceptsOriginalContractsAndNeverContactsRegistry() throws Exception {
        SALES.respond(200, salesPayload(salesDocument("OLD", null, null, null, null)));
        REGISTRY.respond(500, "must not be requested");

        var response = search(VIN, "documents");

        assertThat(response.httpStatus()).isEqualTo(200);
        assertThat(response.body().path("status").asText()).isEqualTo("COMPLETE");
        assertThat(response.body().path("sources").size()).isEqualTo(2);
        assertThat(documentIds(response)).containsExactly("SALES:OLD");
        assertThat(response.body().has("vehicle")).isFalse();
        assertThat(response.body().has("integrityStatus")).isFalse();
        assertThat(REGISTRY.requests()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT dossier IS NULL FROM search_snapshot", Boolean.class)).isTrue();
        assertThat(count("source_result")).isEqualTo(2);
    }

    @Test
    void legacySearchRejectsSourceThatExplicitlyReturnsForeignVin() throws Exception {
        SALES.respond(200, salesPayload(
                salesDocument("SECRET-LEGACY", OTHER_VIN, KEY, 1, DIGEST_A),
                salesDocument("MATCHING", VIN, KEY, 1, DIGEST_A)));
        SERVICE.respond(200, servicePayload(serviceDocument("GOOD", VIN, KEY, 1, DIGEST_A)));

        var response = search(VIN, "documents");

        assertThat(response.httpStatus()).isEqualTo(200);
        assertThat(response.body().path("status").asText()).isEqualTo("PARTIAL");
        assertThat(documentIds(response)).containsExactly("SERVICE:GOOD");
        assertSource(response, "SALES", "ERROR", 0, "UPSTREAM_VIN_MISMATCH");
        assertThat(response.body().toString()).doesNotContain("SECRET", OTHER_VIN);
        assertThat(REGISTRY.requests()).isEmpty();
        assertThat(count("document_snapshot")).isEqualTo(1);
    }

    @Test
    void documentWriteFailureRollsBackNewDossierAndAllSourceRows() throws Exception {
        REGISTRY.respond(200, registryPayload(VIN,
                factoryDocument("REJECT", VIN, KEY, 1, DIGEST_A)).toString());
        jdbc.execute("""
                ALTER TABLE document_snapshot ADD CONSTRAINT reject_test_dossier_document
                CHECK (source_document_id <> 'REJECT')
                """);
        try {
            var response = dossier();

            assertThat(response.httpStatus()).isEqualTo(503);
            assertThat(response.body().path("code").asText()).isEqualTo("PERSISTENCE_UNAVAILABLE");
            assertThat(count("search_snapshot")).isZero();
            assertThat(count("source_result")).isZero();
            assertThat(count("document_snapshot")).isZero();
        } finally {
            jdbc.execute("ALTER TABLE document_snapshot DROP CONSTRAINT reject_test_dossier_document");
        }
    }

    private Response dossier() throws Exception {
        return search(VIN, "dossier");
    }

    private Response search(String vin, String route) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/api/v1/vehicles/" + vin + "/" + route))
                .timeout(Duration.ofSeconds(8)).GET().build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), JSON.readTree(response.body()),
                response.headers().firstValue("X-Request-ID").orElse(""),
                response.headers().firstValue("Cache-Control").orElse(""));
    }

    private void assertDossier(Response response, int httpStatus, String status, String integrityStatus) {
        assertThat(response.httpStatus()).isEqualTo(httpStatus);
        assertThat(response.body().path("status").asText()).isEqualTo(status);
        assertThat(response.body().path("integrityStatus").asText()).isEqualTo(integrityStatus);
        assertThat(response.body().path("vin").asText()).isEqualTo(VIN);
        assertThat(response.body().path("sources").size()).isEqualTo(3);
        assertThat(response.body().path("documents").isArray()).isTrue();
        assertThat(response.body().path("groups").isArray()).isTrue();
        assertThat(response.body().path("issues").isArray()).isTrue();
        assertThat(response.body().path("requestId").asText()).isEqualTo(response.requestId());
        assertThat(UUID.fromString(response.requestId())).isNotNull();
        assertThat(response.cacheControl()).contains("no-store");
    }

    private void assertNoVehicle(Response response) {
        assertThat(response.body().path("vehicle").isNull()).isTrue();
    }

    private void assertSource(Response response, String name, String status, int count, String code) {
        var source = find(response.body().path("sources"), "source", name);
        assertThat(source.path("status").asText()).isEqualTo(status);
        assertThat(source.path("documentCount").asInt()).isEqualTo(count);
        assertThat(source.path("errorCode").asText(null)).isEqualTo(code);
    }

    private void assertIssue(Response response, String code, String source, int count) {
        var matching = new ArrayList<JsonNode>();
        for (JsonNode issue : response.body().path("issues")) {
            if (code.equals(issue.path("code").asText())
                    && Objects.equals(source, issue.path("source").asText(null))) {
                matching.add(issue);
            }
        }
        assertThat(matching).hasSize(1);
        assertThat(matching.getFirst().path("count").asInt()).isEqualTo(count);
    }

    private JsonNode group(Response response, String key) {
        return find(response.body().path("groups"), "logicalKey", key);
    }

    private JsonNode version(JsonNode group, int revision, String digest) {
        for (JsonNode version : group.path("versions")) {
            if (version.path("revision").asInt() == revision
                    && digest.equals(version.path("contentSha256").asText())) {
                return version;
            }
        }
        throw new AssertionError("Missing revision " + revision + " with digest " + digest + " in " + group);
    }

    private JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.path(field).asText())) {
                return item;
            }
        }
        throw new AssertionError("Missing " + field + "=" + value + " in " + array);
    }

    private List<String> documentIds(Response response) {
        List<String> ids = new ArrayList<>();
        response.body().path("documents").forEach(document -> ids.add(document.path("id").asText()));
        return ids;
    }

    private List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    private void assertThreeRequests(Response response) {
        assertThat(SALES.requests()).containsExactly(new RecordedRequest(
                "GET", "/sales/vehicles/" + VIN + "/documents", response.requestId()));
        assertThat(SERVICE.requests()).containsExactly(new RecordedRequest(
                "GET", "/service/records?vin=" + VIN, response.requestId()));
        assertThat(REGISTRY.requests()).containsExactly(new RecordedRequest(
                "GET", "/registry/vehicles/" + VIN, response.requestId()));
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private void assertSnapshot(Response response) throws IOException {
        UUID searchId = UUID.fromString(response.body().path("searchId").asText());
        var row = jdbc.queryForMap("SELECT request_id, vin, status, dossier::text AS data FROM search_snapshot WHERE id = ?",
                searchId);
        assertThat(row.get("request_id").toString()).isEqualTo(response.requestId());
        assertThat(row.get("vin")).isEqualTo(VIN);
        assertThat(row.get("status")).isEqualTo(response.body().path("status").asText());
        var data = JSON.readTree(row.get("data").toString());
        for (String field : List.of("vehicle", "integrityStatus", "issues", "groups")) {
            assertThat(data.path(field)).as("persisted dossier %s", field).isEqualTo(response.body().path(field));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM source_result WHERE search_id = ?",
                Long.class, searchId)).isEqualTo(3);
        for (JsonNode source : response.body().path("sources")) {
            var persisted = jdbc.queryForMap("""
                    SELECT status, document_count, error_code FROM source_result
                    WHERE search_id = ? AND source = ?
                    """, searchId, source.path("source").asText());
            assertThat(persisted.get("status")).isEqualTo(source.path("status").asText());
            assertThat(persisted.get("document_count")).isEqualTo(source.path("documentCount").asInt());
            assertThat(persisted.get("error_code")).isEqualTo(source.path("errorCode").asText(null));
        }
        assertThat(jdbc.queryForList("""
                SELECT source || ':' || source_document_id FROM document_snapshot WHERE search_id = ?
                """, String.class, searchId)).containsExactlyInAnyOrderElementsOf(documentIds(response));
    }

    private static ObjectNode salesDocument(String id, String vin, String key, Integer revision, String digest) {
        return addLinkage(JSON.createObjectNode()
                .put("documentId", id).put("name", "Document " + id)
                .put("category", "AGREEMENT").put("uploadedAt", "2025-01-16T08:00:00Z"),
                vin, key, revision, digest);
    }

    private static ObjectNode serviceDocument(String id, String vin, String key, Integer revision, String digest) {
        return addLinkage(JSON.createObjectNode()
                .put("recordId", id).put("description", "Document " + id)
                .put("recordType", "INVOICE").put("recordedOn", "2025-02-15T17:00:00+07:00"),
                vin, key, revision, digest);
    }

    private static ObjectNode factoryDocument(String id, String vin, String key, Integer revision, String digest) {
        return addLinkage(JSON.createObjectNode()
                .put("documentId", id).put("name", "Document " + id)
                .put("category", "CERTIFICATE").put("uploadedAt", "2025-01-15T08:00:00Z"),
                vin, key, revision, digest);
    }

    private static ObjectNode addLinkage(ObjectNode document, String vin, String key, Integer revision, String digest) {
        if (vin != null) {
            document.put("vin", vin);
        }
        if (key != null) {
            document.put("logicalKey", key);
        }
        if (revision != null) {
            document.put("revision", revision);
        }
        if (digest != null) {
            document.put("contentSha256", digest);
        }
        return document;
    }

    private static String salesPayload(ObjectNode... documents) {
        var payload = JSON.createObjectNode();
        var array = payload.putArray("documents");
        for (ObjectNode document : documents) {
            array.add(document);
        }
        return payload.toString();
    }

    private static String servicePayload(ObjectNode... documents) {
        var payload = JSON.createObjectNode();
        var array = payload.putArray("records");
        for (ObjectNode document : documents) {
            array.add(document);
        }
        return payload.toString();
    }

    private static ObjectNode registryPayload(String vin, ObjectNode... documents) {
        var payload = JSON.createObjectNode().put("vin", vin)
                .put("make", "Synthetic Motors").put("model", "Concept One").put("year", 2025)
                .put("bodyStyle", "Coupe").put("color", "Silver").put("engine", "Electric")
                .put("transmission", "Single speed").put("drive", "AWD")
                .put("manufacturedAt", "2025-01-15").put("modelAsset", "/models/concept-car.glb");
        var array = payload.putArray("documents");
        for (ObjectNode document : documents) {
            array.add(document);
        }
        return payload;
    }

    private record Response(int httpStatus, JsonNode body, String requestId, String cacheControl) {
    }

    private record RecordedRequest(String method, String uri, String requestId) {
    }

    @FunctionalInterface
    private interface Responder {
        void respond(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private static final class Stub implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final ConcurrentLinkedQueue<RecordedRequest> requests = new ConcurrentLinkedQueue<>();
        private volatile Responder responder;

        Stub() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                respond(500, "fixture not set");
                server.setExecutor(executor);
                server.createContext("/", this::handle);
                server.start();
            } catch (IOException error) {
                throw new IllegalStateException("Unable to start upstream stub", error);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        List<RecordedRequest> requests() {
            return List.copyOf(requests);
        }

        void reset(String body) {
            requests.clear();
            respond(200, body);
        }

        void respond(int status, String body) {
            responder = exchange -> send(exchange, status, body);
        }

        void afterBarrier(String body, CountDownLatch barrier) {
            responder = exchange -> {
                barrier.countDown();
                if (barrier.await(5, TimeUnit.SECONDS)) {
                    send(exchange, 200, body);
                } else {
                    send(exchange, 500, "independent parallel-call barrier not satisfied");
                }
            };
        }

        void delayed(String body, CountDownLatch release) {
            responder = exchange -> {
                if (release.await(10, TimeUnit.SECONDS)) {
                    send(exchange, 200, body);
                }
            };
        }

        private void handle(HttpExchange exchange) {
            try (exchange) {
                requests.add(new RecordedRequest(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("X-Request-ID")));
                responder.respond(exchange);
            } catch (IOException ignored) {
                // A deadline test may close the connection before the mock can reply.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private static void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
