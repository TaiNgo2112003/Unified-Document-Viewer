package com.documentviewer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the public API and database against independently defined upstream
 * contracts, using real HTTP sockets and PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class DocumentViewerIntegrationTest {
    private static final String VIN = "TEST1234567890123";
    private static final String EMPTY_SALES = """
            {"documents":[]}
            """;
    private static final String EMPTY_SERVICE = """
            {"records":[]}
            """;
    private static final String SALES_DOCUMENT = """
            {"documents":[{"documentId":"D-001","name":"Sales agreement",
              "category":"AGREEMENT","uploadedAt":"2025-11-10T08:00:00Z"}]}
            """;
    private static final String SERVICE_DOCUMENT = """
            {"records":[{"recordId":"S-001","description":"Service invoice",
              "recordType":"INVOICE","recordedOn":"2025-12-12T17:30:00+07:00"}]}
            """;

    private static final UpstreamStub SALES = new UpstreamStub();
    private static final UpstreamStub SERVICE = new UpstreamStub();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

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
        registry.add("app.upstreams.request-timeout", () -> "1500ms");
        registry.add("app.upstreams.connect-timeout", () -> "500ms");
        registry.add("app.search.max-concurrent", () -> "2");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void resetFixtures() {
        jdbc.execute("TRUNCATE document_snapshot, source_result, search_snapshot");
        SALES.reset(EMPTY_SALES);
        SERVICE.reset(EMPTY_SERVICE);
    }

    @AfterAll
    static void stopMocks() {
        SALES.close();
        SERVICE.close();
        CLIENT.close();
    }

    @Test
    void normalizesVinAndMergesBothSourcesWithCorrelationAndPersistence() throws Exception {
        SALES.respond(200, SALES_DOCUMENT);
        SERVICE.respond(200, SERVICE_DOCUMENT);

        var response = search("%20test1234567890123%20");

        assertResult(response, 200, "COMPLETE");
        assertThat(documentIds(response)).containsExactly("SERVICE:S-001", "SALES:D-001");
        var serviceDocument = response.body().path("documents").get(0);
        assertThat(serviceDocument.path("source").asText()).isEqualTo("SERVICE");
        assertThat(serviceDocument.path("sourceDocumentId").asText()).isEqualTo("S-001");
        assertThat(serviceDocument.path("title").asText()).isEqualTo("Service invoice");
        assertThat(serviceDocument.path("type").asText()).isEqualTo("SERVICE_INVOICE");
        assertThat(serviceDocument.path("createdAt").asText()).isEqualTo("2025-12-12T10:30:00Z");
        var salesDocument = response.body().path("documents").get(1);
        assertThat(salesDocument.path("source").asText()).isEqualTo("SALES");
        assertThat(salesDocument.path("title").asText()).isEqualTo("Sales agreement");
        assertThat(salesDocument.path("type").asText()).isEqualTo("SALES_AGREEMENT");
        assertThat(salesDocument.path("createdAt").asText()).isEqualTo("2025-11-10T08:00:00Z");

        assertSource(response, "SALES", "SUCCESS", 1, null);
        assertSource(response, "SERVICE", "SUCCESS", 1, null);
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
        assertThat(count("search_snapshot")).isEqualTo(1);
        assertThat(count("source_result")).isEqualTo(2);
        assertThat(count("document_snapshot")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INVALID",
            "TEST12345678901234",
            "IEST1234567890123",
            "OEST1234567890123",
            "QEST1234567890123",
            "TEST123456789012!",
            "T%C3%89ST1234567890123",
            "%20%20"
    })
    void invalidVinReturns400WithoutAccessingUpstreamsOrDatabase(String pathVin) throws Exception {
        var response = search(pathVin);

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.body().path("code").asText()).isEqualTo("INVALID_VIN");
        assertThat(response.body().path("message").asText()).isNotBlank();
        assertCorrelation(response);
        assertThat(SALES.requests()).isEmpty();
        assertThat(SERVICE.requests()).isEmpty();
        assertEmptyDatabase();
    }

    @Test
    void deduplicatesWithinSourceOnlyAndUsesStableOrderForEqualDates() throws Exception {
        double duplicateCount = metricCount("document.source.duplicates", "?tag=source:SALES");
        SALES.respond(200, """
                {"documents":[
                  {"documentId":"SHARED","name":"Old agreement","category":"AGREEMENT",
                   "uploadedAt":"2025-09-10T08:00:00Z"},
                  {"documentId":"SHARED","name":"New agreement","category":"AGREEMENT",
                   "uploadedAt":"2025-11-10T08:00:00Z"},
                  {"documentId":"SHARED","name":"Conflicting title","category":"AGREEMENT",
                   "uploadedAt":"2025-11-10T08:00:00Z"},
                  {"documentId":"A","name":"Unmapped category","category":"SPECIAL",
                   "uploadedAt":"2025-11-10T08:00:00Z"},
                  {"documentId":"B","name":"Older document","category":"AGREEMENT",
                   "uploadedAt":"2025-10-10T08:00:00Z"}
                ]}
                """);
        SERVICE.respond(200, """
                {"records":[
                  {"recordId":"SHARED","description":"Different source, same ID",
                   "recordType":"INVOICE","recordedOn":"2025-11-10T15:00:00+07:00"},
                  {"recordId":"Z","description":"Most recent document",
                   "recordType":"INVOICE","recordedOn":"2025-12-12T17:30:00+07:00"}
                ]}
                """);

        var response = search(VIN);

        assertResult(response, 200, "COMPLETE");
        assertThat(documentIds(response)).containsExactly(
                "SERVICE:Z", "SALES:A", "SALES:SHARED", "SERVICE:SHARED", "SALES:B");
        assertThat(response.body().path("documents").get(1).path("type").asText()).isEqualTo("OTHER");
        assertThat(response.body().path("documents").get(2).path("title").asText())
                .isEqualTo("New agreement");
        assertSource(response, "SALES", "SUCCESS", 3, null);
        assertSource(response, "SERVICE", "SUCCESS", 2, null);
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
        assertThat(count("document_snapshot")).isEqualTo(5);
        assertThat(metricCount("document.source.duplicates", "?tag=source:SALES"))
                .isEqualTo(duplicateCount + 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void successfulEmptySourceDoesNotMakeResultPartial(boolean salesEmpty) throws Exception {
        SALES.respond(200, salesEmpty ? EMPTY_SALES : SALES_DOCUMENT);
        SERVICE.respond(200, salesEmpty ? SERVICE_DOCUMENT : EMPTY_SERVICE);

        var response = search(VIN);

        assertResult(response, 200, "COMPLETE");
        assertThat(documentIds(response)).containsExactly(salesEmpty ? "SERVICE:S-001" : "SALES:D-001");
        assertSource(response, "SALES", "SUCCESS", salesEmpty ? 0 : 1, null);
        assertSource(response, "SERVICE", "SUCCESS", salesEmpty ? 1 : 0, null);
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
    }

    @Test
    void bothSuccessfulEmptySourcesReturnCompleteSearch() throws Exception {
        var response = search(VIN);

        assertResult(response, 200, "COMPLETE");
        assertThat(documentIds(response)).isEmpty();
        assertSource(response, "SALES", "SUCCESS", 0, null);
        assertSource(response, "SERVICE", "SUCCESS", 0, null);
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
        assertThat(count("document_snapshot")).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void isolatesHttpErrorsAndPreservesHealthySourceWithoutRetry(boolean salesFails) throws Exception {
        SALES.respond(salesFails ? 500 : 200, salesFails ? "private upstream error" : SALES_DOCUMENT);
        SERVICE.respond(salesFails ? 200 : 503, salesFails ? SERVICE_DOCUMENT : "private upstream error");

        var response = search(VIN);

        assertResult(response, 200, "PARTIAL");
        assertThat(documentIds(response)).containsExactly(salesFails ? "SERVICE:S-001" : "SALES:D-001");
        assertSource(response, salesFails ? "SALES" : "SERVICE", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertSource(response, salesFails ? "SERVICE" : "SALES", "SUCCESS", 1, null);
        assertThat(response.body().toString()).doesNotContain("private upstream error");
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
    }

    @Test
    void emptyHealthySourceAndHttpFailureReturnPartialWithNoDocuments() throws Exception {
        SALES.respond(500, "error");

        var response = search(VIN);

        assertResult(response, 200, "PARTIAL");
        assertThat(documentIds(response)).isEmpty();
        assertSource(response, "SALES", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertSource(response, "SERVICE", "SUCCESS", 0, null);
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
    }

    @Test
    void timeoutWhileReadingBodyRetainsHealthyDocumentsAndNextSearchRecovers() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        SALES.delayResponseBody(SALES_DOCUMENT, release);
        SERVICE.respond(200, SERVICE_DOCUMENT);
        try {
            var response = search(VIN);

            assertResult(response, 200, "PARTIAL");
            assertThat(documentIds(response)).containsExactly("SERVICE:S-001");
            assertSource(response, "SALES", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertSource(response, "SERVICE", "SUCCESS", 1, null);
            assertUpstreamRequests(response);
            assertSavedSnapshot(response);
        } finally {
            release.countDown();
        }

        SALES.respond(200, SALES_DOCUMENT);
        var recovered = search(VIN);
        assertResult(recovered, 200, "COMPLETE");
        assertThat(documentIds(recovered)).containsExactly("SERVICE:S-001", "SALES:D-001");
        assertThat(count("search_snapshot")).isEqualTo(2);
        assertSavedSnapshot(recovered);
    }

    @Test
    void timeoutBeforeHeadersWithEmptyHealthySourceStillReturnsPartial() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        SERVICE.delayResponse(SERVICE_DOCUMENT, release);
        try {
            var response = search(VIN);

            assertResult(response, 200, "PARTIAL");
            assertThat(documentIds(response)).isEmpty();
            assertSource(response, "SALES", "SUCCESS", 0, null);
            assertSource(response, "SERVICE", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertUpstreamRequests(response);
            assertSavedSnapshot(response);
        } finally {
            release.countDown();
        }
    }

    @Test
    void bothHttpFailuresReturn502AndSaveFailedSnapshot() throws Exception {
        SALES.respond(500, "error");
        SERVICE.respond(503, "error");

        var response = search(VIN);

        assertResult(response, 502, "FAILED");
        assertThat(documentIds(response)).isEmpty();
        assertSource(response, "SALES", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertSource(response, "SERVICE", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
    }

    @Test
    void bothTimeoutsReturn504AndSaveFailedSnapshot() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        SALES.delayResponse(SALES_DOCUMENT, release);
        SERVICE.delayResponse(SERVICE_DOCUMENT, release);
        try {
            var response = search(VIN);

            assertResult(response, 504, "FAILED");
            assertThat(documentIds(response)).isEmpty();
            assertSource(response, "SALES", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertSource(response, "SERVICE", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertUpstreamRequests(response);
            assertSavedSnapshot(response);
        } finally {
            release.countDown();
        }
    }

    @Test
    void timeoutPlusHttpErrorReturns502() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        SALES.delayResponse(SALES_DOCUMENT, release);
        SERVICE.respond(502, "error");
        try {
            var response = search(VIN);

            assertResult(response, 502, "FAILED");
            assertThat(documentIds(response)).isEmpty();
            assertSource(response, "SALES", "TIMEOUT", 0, "UPSTREAM_TIMEOUT");
            assertSource(response, "SERVICE", "ERROR", 0, "UPSTREAM_HTTP_ERROR");
            assertUpstreamRequests(response);
            assertSavedSnapshot(response);
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{malformed",
            "{}",
            "{\"documents\":null}",
            "{\"documents\":[]} {\"documents\":[]}",
            """
            {"documents":[{"documentId":12,"name":"Wrong ID type","category":"AGREEMENT","uploadedAt":"2025-11-10T08:00:00Z"}]}
            """,
            """
            {"documents":[{"name":"Missing ID","category":"AGREEMENT","uploadedAt":"2025-11-10T08:00:00Z"}]}
            """,
            """
            {"documents":[{"documentId":"D-001","name":" ","category":"AGREEMENT","uploadedAt":"2025-11-10T08:00:00Z"}]}
            """,
            """
            {"documents":[{"documentId":"D-001","name":"Agreement","category":" ","uploadedAt":"2025-11-10T08:00:00Z"}]}
            """,
            """
            {"documents":[{"documentId":"D-001","name":"Agreement","category":"AGREEMENT","uploadedAt":"yesterday"}]}
            """,
            """
            {"documents":[
              {"documentId":"D-001","name":"Valid","category":"AGREEMENT","uploadedAt":"2025-11-10T08:00:00Z"},
              {"documentId":"D-002","name":"Invalid","category":"AGREEMENT"}
            ]}
            """
    })
    void invalidPayloadFailsEntireSourceAndRetainsOtherSource(String malformed) throws Exception {
        SALES.respond(200, malformed);
        SERVICE.respond(200, SERVICE_DOCUMENT);

        var response = search(VIN);

        assertResult(response, 200, "PARTIAL");
        assertThat(documentIds(response)).containsExactly("SERVICE:S-001");
        assertSource(response, "SALES", "ERROR", 0, "UPSTREAM_INVALID_RESPONSE");
        assertSource(response, "SERVICE", "SUCCESS", 1, null);
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
    }

    @Test
    void servicePayloadWithInvalidTimestampAlsoFailsItsSource() throws Exception {
        SALES.respond(200, SALES_DOCUMENT);
        SERVICE.respond(200, """
                {"records":[{"recordId":"S-001","description":"Invoice",
                  "recordType":"INVOICE","recordedOn":"2025-12-12T17:30:00"}]}
                """);

        var response = search(VIN);

        assertResult(response, 200, "PARTIAL");
        assertThat(documentIds(response)).containsExactly("SALES:D-001");
        assertSource(response, "SERVICE", "ERROR", 0, "UPSTREAM_INVALID_RESPONSE");
        assertUpstreamRequests(response);
        assertSavedSnapshot(response);
    }

    @Test
    void bothHttpRequestsArriveBeforeEitherUpstreamReturns() throws Exception {
        // A sequential implementation blocks waiting for the first response and
        // cannot satisfy this barrier within the source deadline.
        CountDownLatch bothArrived = new CountDownLatch(2);
        SALES.respondAfterBothArrive(SALES_DOCUMENT, bothArrived);
        SERVICE.respondAfterBothArrive(SERVICE_DOCUMENT, bothArrived);

        var response = search(VIN);

        assertResult(response, 200, "COMPLETE");
        assertThat(bothArrived.getCount()).isZero();
        assertThat(documentIds(response)).containsExactly("SERVICE:S-001", "SALES:D-001");
        assertUpstreamRequests(response);
    }

    @Test
    void sameVinConcurrentRequestsCreateDistinctSnapshots() throws Exception {
        SALES.respond(200, SALES_DOCUMENT);
        SERVICE.respond(200, SERVICE_DOCUMENT);

        var firstFuture = CLIENT.sendAsync(searchRequest(VIN), HttpResponse.BodyHandlers.ofString());
        var secondFuture = CLIENT.sendAsync(searchRequest(VIN), HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(firstFuture, secondFuture).get(10, TimeUnit.SECONDS);
        var first = parse(firstFuture.join());
        var second = parse(secondFuture.join());

        assertResult(first, 200, "COMPLETE");
        assertResult(second, 200, "COMPLETE");
        assertThat(first.body().path("searchId").asText()).isNotEqualTo(second.body().path("searchId").asText());
        assertThat(first.body().path("requestId").asText()).isNotEqualTo(second.body().path("requestId").asText());
        assertThat(SALES.requests()).hasSize(2);
        assertThat(SERVICE.requests()).hasSize(2);
        assertThat(count("search_snapshot")).isEqualTo(2);
        assertThat(count("source_result")).isEqualTo(4);
        assertThat(count("document_snapshot")).isEqualTo(4);
        assertSavedSnapshot(first);
        assertSavedSnapshot(second);
    }

    @Test
    void rejectsExcessSearchesWithoutStartingUpstreamCallsAndReleasesCapacity() throws Exception {
        // Two searches occupy the configured capacity until all four mock replies are released.
        CountDownLatch allCallsArrived = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        SALES.delayResponse(SALES_DOCUMENT, allCallsArrived, release);
        SERVICE.delayResponse(SERVICE_DOCUMENT, allCallsArrived, release);
        var first = CLIENT.sendAsync(searchRequest(VIN), HttpResponse.BodyHandlers.ofString());
        var second = CLIENT.sendAsync(searchRequest(VIN), HttpResponse.BodyHandlers.ofString());
        try {
            assertThat(allCallsArrived.await(5, TimeUnit.SECONDS)).isTrue();
            var busy = search(VIN);
            assertThat(busy.status()).isEqualTo(503);
            assertThat(busy.body().path("code").asText()).isEqualTo("SEARCH_BUSY");
            assertCorrelation(busy);
            assertThat(SALES.requests()).hasSize(2);
            assertThat(SERVICE.requests()).hasSize(2);
            assertEmptyDatabase();
        } finally {
            release.countDown();
            CompletableFuture.allOf(first, second).get(8, TimeUnit.SECONDS);
        }

        assertResult(parse(first.get(8, TimeUnit.SECONDS)), 200, "COMPLETE");
        assertResult(parse(second.get(8, TimeUnit.SECONDS)), 200, "COMPLETE");
        SALES.respond(200, SALES_DOCUMENT);
        SERVICE.respond(200, SERVICE_DOCUMENT);
        assertResult(search(VIN), 200, "COMPLETE");
        assertThat(count("search_snapshot")).isEqualTo(3);
    }

    @Test
    void repeatedSearchFetchesFreshDocumentsAndPreservesPreviousSnapshot() throws Exception {
        SALES.respond(200, SALES_DOCUMENT);
        var first = search(VIN);
        assertResult(first, 200, "COMPLETE");
        SALES.respond(200, EMPTY_SALES);
        SERVICE.respond(200, SERVICE_DOCUMENT);

        var second = search(VIN);

        assertResult(second, 200, "COMPLETE");
        assertThat(documentIds(first)).containsExactly("SALES:D-001");
        assertThat(documentIds(second)).containsExactly("SERVICE:S-001");
        assertThat(SALES.requests()).hasSize(2);
        assertThat(SERVICE.requests()).hasSize(2);
        assertThat(count("search_snapshot")).isEqualTo(2);
        assertSavedSnapshot(first);
        assertSavedSnapshot(second);
    }

    @Test
    void writeFailureRollsBackEntireSnapshotAndReturns503() throws Exception {
        SALES.respond(200, SALES_DOCUMENT);
        SERVICE.respond(200, SERVICE_DOCUMENT);
        double previousFailures = metricCount("document.persistence.failures", "");
        // Inject a PostgreSQL failure after snapshot/source metadata can be inserted.
        // The application must roll back the entire transaction and report the failure.
        jdbc.execute("""
                ALTER TABLE document_snapshot ADD CONSTRAINT reject_test_service_document
                CHECK (source_document_id <> 'S-001')
                """);
        try {
            var response = search(VIN);

            assertThat(response.status()).isEqualTo(503);
            assertThat(response.body().path("code").asText()).isEqualTo("PERSISTENCE_UNAVAILABLE");
            assertCorrelation(response);
            assertEmptyDatabase();
            assertUpstreamRequests(response);
            assertThat(metricCount("document.persistence.failures", "")).isEqualTo(previousFailures + 1);
        } finally {
            jdbc.execute("ALTER TABLE document_snapshot DROP CONSTRAINT reject_test_service_document");
        }
    }

    @Test
    void exposesSearchAndUpstreamMetricsByOutcome() throws Exception {
        double completeBefore = metricCount("document.search.duration", "?tag=status:COMPLETE");
        double partialBefore = metricCount("document.search.duration", "?tag=status:PARTIAL");
        double salesSuccessBefore = metricCount("document.source.duration", "?tag=source:SALES&tag=status:SUCCESS");
        double salesErrorBefore = metricCount("document.source.duration", "?tag=source:SALES&tag=status:ERROR");
        double serviceSuccessBefore = metricCount("document.source.duration", "?tag=source:SERVICE&tag=status:SUCCESS");

        SALES.respond(200, SALES_DOCUMENT);
        SERVICE.respond(200, SERVICE_DOCUMENT);
        assertResult(search(VIN), 200, "COMPLETE");
        SALES.respond(500, "error");
        assertResult(search(VIN), 200, "PARTIAL");

        assertThat(metricCount("document.search.duration", "?tag=status:COMPLETE"))
                .isEqualTo(completeBefore + 1);
        assertThat(metricCount("document.search.duration", "?tag=status:PARTIAL"))
                .isEqualTo(partialBefore + 1);
        assertThat(metricCount("document.source.duration", "?tag=source:SALES&tag=status:SUCCESS"))
                .isEqualTo(salesSuccessBefore + 1);
        assertThat(metricCount("document.source.duration", "?tag=source:SALES&tag=status:ERROR"))
                .isEqualTo(salesErrorBefore + 1);
        assertThat(metricCount("document.source.duration", "?tag=source:SERVICE&tag=status:SUCCESS"))
                .isEqualTo(serviceSuccessBefore + 2);
    }

    private HttpRequest searchRequest(String pathVin) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/api/v1/vehicles/" + pathVin + "/documents"))
                .timeout(Duration.ofSeconds(8))
                .GET()
                .build();
    }

    private ApiResponse search(String pathVin) throws IOException, InterruptedException {
        return parse(CLIENT.send(searchRequest(pathVin), HttpResponse.BodyHandlers.ofString()));
    }

    private double metricCount(String name, String tags) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/actuator/metrics/" + name + tags))
                .timeout(Duration.ofSeconds(8))
                .GET().build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404) {
            return 0;
        }
        assertThat(response.statusCode()).isEqualTo(200);
        for (JsonNode measurement : JSON.readTree(response.body()).path("measurements")) {
            if ("COUNT".equals(measurement.path("statistic").asText())) {
                return measurement.path("value").asDouble();
            }
        }
        throw new AssertionError("COUNT measurement missing for " + name + tags);
    }

    private static ApiResponse parse(HttpResponse<String> response) throws IOException {
        return new ApiResponse(
                response.statusCode(),
                JSON.readTree(response.body()),
                response.headers().firstValue("X-Request-ID").orElse(""),
                response.headers().firstValue("Cache-Control").orElse(""));
    }

    private void assertResult(ApiResponse response, int expectedStatus, String expectedResult) {
        assertThat(response.status()).isEqualTo(expectedStatus);
        assertThat(response.body().path("status").asText()).isEqualTo(expectedResult);
        assertThat(response.body().path("vin").asText()).isEqualTo(VIN);
        assertThat(response.body().path("documents").isArray()).isTrue();
        assertThat(response.body().path("sources").isArray()).isTrue();
        assertThat(response.body().path("sources").size()).isEqualTo(2);
        assertThat(UUID.fromString(response.body().path("searchId").asText())).isNotNull();
        assertThat(Instant.parse(response.body().path("searchedAt").asText())).isNotNull();
        assertCorrelation(response);
        assertThat(response.cacheControl()).contains("no-store");
    }

    private void assertCorrelation(ApiResponse response) {
        assertThat(UUID.fromString(response.requestId())).isNotNull();
        assertThat(response.body().path("requestId").asText()).isEqualTo(response.requestId());
    }

    private void assertSource(ApiResponse response, String sourceName, String status, int documentCount,
                              String errorCode) {
        var source = findSource(response, sourceName);
        assertThat(source.path("status").asText()).isEqualTo(status);
        assertThat(source.path("documentCount").isIntegralNumber()).isTrue();
        assertThat(source.path("documentCount").asInt()).isEqualTo(documentCount);
        if (errorCode == null) {
            assertThat(source.path("errorCode").isMissingNode() || source.path("errorCode").isNull()).isTrue();
        } else {
            assertThat(source.path("errorCode").asText()).isEqualTo(errorCode);
        }
    }

    private JsonNode findSource(ApiResponse response, String name) {
        for (JsonNode source : response.body().path("sources")) {
            if (name.equals(source.path("source").asText())) {
                return source;
            }
        }
        throw new AssertionError("Source missing: " + name);
    }

    private List<String> documentIds(ApiResponse response) {
        List<String> ids = new ArrayList<>();
        for (JsonNode document : response.body().path("documents")) {
            ids.add(document.path("id").asText());
        }
        return ids;
    }

    private void assertUpstreamRequests(ApiResponse response) {
        assertThat(SALES.requests()).containsExactly(new RecordedRequest(
                "GET", "/sales/vehicles/" + VIN + "/documents", response.requestId()));
        assertThat(SERVICE.requests()).containsExactly(new RecordedRequest(
                "GET", "/service/records?vin=" + VIN, response.requestId()));
    }

    private long count(String tableName) {
        return jdbc.queryForObject("SELECT count(*) FROM " + tableName, Long.class);
    }

    private void assertEmptyDatabase() {
        assertThat(count("search_snapshot")).isZero();
        assertThat(count("source_result")).isZero();
        assertThat(count("document_snapshot")).isZero();
    }

    private void assertSavedSnapshot(ApiResponse response) {
        UUID searchId = UUID.fromString(response.body().path("searchId").asText());
        var snapshot = jdbc.queryForMap(
                "SELECT request_id, vin, status, duration_ms FROM search_snapshot WHERE id = ?", searchId);
        assertThat(snapshot.get("request_id").toString()).isEqualTo(response.requestId());
        assertThat(snapshot.get("vin")).isEqualTo(VIN);
        assertThat(snapshot.get("status")).isEqualTo(response.body().path("status").asText());
        assertThat(((Number) snapshot.get("duration_ms")).longValue()).isNotNegative();

        int storedSources = jdbc.queryForObject(
                "SELECT count(*) FROM source_result WHERE search_id = ?", Integer.class, searchId);
        assertThat(storedSources).isEqualTo(2);
        for (JsonNode source : response.body().path("sources")) {
            var row = jdbc.queryForMap("""
                    SELECT status, document_count, error_code, duration_ms
                    FROM source_result WHERE search_id = ? AND source = ?
                    """, searchId, source.path("source").asText());
            assertThat(row.get("status")).isEqualTo(source.path("status").asText());
            assertThat(row.get("document_count")).isEqualTo(source.path("documentCount").asInt());
            assertThat(row.get("error_code")).isEqualTo(source.path("errorCode").asText(null));
            assertThat(((Number) row.get("duration_ms")).longValue()).isNotNegative();
        }
        int storedDocuments = jdbc.queryForObject(
                "SELECT count(*) FROM document_snapshot WHERE search_id = ?", Integer.class, searchId);
        assertThat(storedDocuments).isEqualTo(response.body().path("documents").size());
        for (JsonNode document : response.body().path("documents")) {
            var row = jdbc.queryForMap("""
                    SELECT title, type, created_at FROM document_snapshot
                    WHERE search_id = ? AND source = ? AND source_document_id = ?
                    """, searchId, document.path("source").asText(), document.path("sourceDocumentId").asText());
            assertThat(row.get("title")).isEqualTo(document.path("title").asText());
            assertThat(row.get("type")).isEqualTo(document.path("type").asText());
            var actualTimestamp = jdbc.queryForObject("""
                    SELECT extract(epoch FROM created_at)::bigint FROM document_snapshot
                    WHERE search_id = ? AND source = ? AND source_document_id = ?
                    """, Long.class, searchId, document.path("source").asText(),
                    document.path("sourceDocumentId").asText());
            assertThat(actualTimestamp).isEqualTo(Instant.parse(document.path("createdAt").asText()).getEpochSecond());
        }
    }

    private record ApiResponse(int status, JsonNode body, String requestId, String cacheControl) {
    }

    private record RecordedRequest(String method, String uri, String requestId) {
    }

    @FunctionalInterface
    private interface Responder {
        void respond(HttpExchange exchange) throws IOException, InterruptedException;
    }

    /**
     * Independent, resettable upstream fixture. Each instance binds a real random port.
     * Latches make timeout and concurrency scenarios reproducible without timing
     * assumptions about how fast a development machine executes requests.
     */
    private static final class UpstreamStub implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final ConcurrentLinkedQueue<RecordedRequest> requests = new ConcurrentLinkedQueue<>();
        private volatile Responder responder;

        UpstreamStub() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                respond(200, "{}");
                server.createContext("/", this::handle);
                server.setExecutor(executor);
                server.start();
            } catch (IOException error) {
                throw new IllegalStateException("Could not bind mock upstream", error);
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

        void delayResponse(String body, CountDownLatch release) {
            delayResponse(body, new CountDownLatch(0), release);
        }

        void delayResponse(String body, CountDownLatch arrived, CountDownLatch release) {
            responder = exchange -> {
                arrived.countDown();
                if (release.await(10, TimeUnit.SECONDS)) {
                    send(exchange, 200, body);
                } else {
                    send(exchange, 500, "test fixture wait expired");
                }
            };
        }

        void delayResponseBody(String body, CountDownLatch release) {
            responder = exchange -> {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().flush();
                if (release.await(10, TimeUnit.SECONDS)) {
                    exchange.getResponseBody().write(bytes);
                }
            };
        }

        void respondAfterBothArrive(String body, CountDownLatch bothArrived) {
            responder = exchange -> {
                bothArrived.countDown();
                if (bothArrived.await(5, TimeUnit.SECONDS)) {
                    send(exchange, 200, body);
                } else {
                    send(exchange, 500, "other request never arrived");
                }
            };
        }

        private void handle(HttpExchange exchange) {
            try (exchange) {
                requests.add(new RecordedRequest(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("X-Request-ID")));
                responder.respond(exchange);
            } catch (IOException ignored) {
                // Timeout tests may cause the backend to close the remote socket.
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
