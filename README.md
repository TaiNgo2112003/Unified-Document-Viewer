# Unified Document Viewer

**Keyloop technical challenge · Scenario D · Backend implementation**

A dealership employee searches by VIN and receives one consolidated list of Sales and Service document metadata. The backend contacts two independent mock HTTP APIs concurrently, normalizes their contracts, reports source availability and persists each search snapshot in PostgreSQL. A small same-origin web client is included for demonstration.

## Extended vehicle dossier

The browser now uses `GET /api/v1/vehicles/{vin}/dossier`, launching Sales, Service and Vehicle Registry requests concurrently. The registry supplies a synthetic factory profile, detailed specifications, and original certificates. The factory gallery displays exterior, interior and electric powertrain photos, followed by an interactive 3D model that can be rotated and zoomed. All photos are generated demo illustrations.

Try **TEST1234567890123** for a verified dossier and **TEST1234567890129** for a deliberate identity and revision incident. The incident demonstrates VIN quarantine, comparison of reported document digests, two conflicting versions, and traceable source references. Availability (COMPLETE/PARTIAL/FAILED) is independent of integrity (VERIFIED/UNVERIFIED/REVIEW_REQUIRED). The original `/documents` endpoint remains available.

- [Vehicle dossier design and integrity rules](docs/DOSSIER_EXTENSION.md)
- [3D asset attribution](src/main/resources/static/models/ATTRIBUTION.txt)

```bash
curl -i http://localhost:8080/api/v1/vehicles/TEST1234567890129/dossier
```

## Design

- [System Design Document](docs/SYSTEM_DESIGN.md) — architecture, data flow, technology rationale, assumptions, observability and GenAI-assisted design.
- [OpenAPI contract](docs/openapi.yaml) — endpoint and response schemas.
- [Independent test cases](docs/TEST_CASES.md) — acceptance criteria and verification evidence.
- [Video presentation script](docs/VIDEO_SCRIPT.md) — suggested 7–8 minute walkthrough.

## Public cloud demo

Open [vehicle-viewer.trustwowdev.io.vn](https://vehicle-viewer.trustwowdev.io.vn). The service runs on Render (Singapore) with a managed PostgreSQL 16 instance on its private network. Cloudflare manages the public DNS CNAME, and Render terminates HTTPS. The deployment does not rely on the developer's computer.

The private GitHub repository and `render.yaml` Blueprint reproduce the infrastructure. A cloud-specific Dockerfile starts the same Spring Boot JAR and a lightweight WireMock JVM using the existing three logical mock API contracts. The cloud entrypoint namespaces fixture files, interprets the managed PostgreSQL connection URL without logging credentials, and allows slower startup on the free compute plan. The cloud timeout configuration deliberately accommodates slower CPU, with longer delay fixtures for fault scenarios. The original Docker Compose topology remains available for independent local testing.

The cloud configuration was verified on the public HTTPS domain with all seven dossier fixtures, including both-source/three-source timeout behavior, integrity conflicts, and the browser gallery including its interactive 3D model. The Render-managed database was provisioned independently and the health/readiness and persistent search endpoints succeeded.

The free Render service may sleep after inactivity and can take time to wake. Free Render PostgreSQL instances expire after 30 days; migrate to a longer-lived PostgreSQL plan/provider if the demonstration is needed beyond that period.

## Run locally

### Docker Compose (recommended)

Prerequisites: Docker Engine/Desktop with Compose, network access to download images, and free local ports 8080, 8081, 8082, 8083 and 5432.

```bash
docker compose up --build -d
docker compose ps
curl -f http://localhost:8080/actuator/health
```

The first build may take several minutes. When the health response shows `UP`, open **http://localhost:8080**.

If port 8080 is already occupied, run `VIEWER_PORT=8090 docker compose up --build -d` and substitute 8090 in the viewer URLs below. Set `VIEWER_PORT=8090` in a local `.env` to persist that choice across Compose commands. For the host Java option, use `PORT=8090 java -jar target/unified-document-viewer-0.1.0.jar`.

| Service | Local address |
|---|---|
| Viewer API and client harness | http://localhost:8080 |
| Sales mock | http://localhost:8081 |
| Service mock | http://localhost:8082 |
| Vehicle Registry mock | http://localhost:8083 |
| PostgreSQL | localhost:5432 |

The published ports bind to loopback. The Compose database credentials are synthetic local development credentials. Flyway creates the schema automatically and the named volume preserves search snapshots across restarts.

```bash
docker compose logs -f app
docker compose down
```

The volume is retained by the normal shutdown command.

### Run Java on the host

Prerequisites: Java 21, Docker running for PostgreSQL and the mocks. Maven Wrapper downloads Maven 3.9.12 on the first run.

```bash
docker compose up -d postgres sales service registry
./mvnw -B -ntp -DskipTests package
java -jar target/unified-document-viewer-0.1.0.jar
```

On Windows, use `mvnw.cmd` in place of `./mvnw`. Start only one backend on port 8080.

Configuration can be overridden using `DB_URL`, `DB_USER`, `DB_PASSWORD`, `SALES_BASE_URL`, `SERVICE_BASE_URL`, `REGISTRY_BASE_URL`, `UPSTREAM_CONNECT_TIMEOUT` (default 500ms), `UPSTREAM_REQUEST_TIMEOUT` (default 1500ms), `MAX_CONCURRENT_SEARCHES` (default 32), and `PORT`.

## Try the API and UI

```bash
curl -i http://localhost:8080/api/v1/vehicles/TEST1234567890123/documents
curl -i http://localhost:8080/api/v1/vehicles/TEST1234567890125/documents
curl -i http://localhost:8080/api/v1/vehicles/INVALID/documents
```

The following counts apply to the original two-source /documents API. The browser dossier additionally includes Registry documents.

| VIN | Expected HTTP | Search outcome |
|---|---:|---|
| TEST1234567890123 | 200 | COMPLETE — 4 documents from both sources |
| TEST1234567890124 | 200 | COMPLETE — empty list |
| TEST1234567890125 | 200 | PARTIAL — Sales HTTP error, two Service documents |
| TEST1234567890126 | 200 | PARTIAL — Service timeout, two Sales documents |
| TEST1234567890127 | 502 | FAILED — both HTTP errors |
| TEST1234567890128 | 504 | FAILED — both sources timed out |
| INVALID | 400 | INVALID_VIN |

Each search result includes `searchId`, `requestId`, VIN, timestamp, overall status, source-specific status and the aggregated documents. A partial search with zero documents still indicates incomplete results. IDs are source-qualified, timestamps are UTC, and documents are ordered newest first.

Inspect data persistence independently of the API:

```bash
docker compose exec -T postgres psql -U viewer -d document_viewer -c \
  'SELECT id, vin, status, searched_at FROM search_snapshot ORDER BY searched_at DESC LIMIT 10;'
docker compose exec -T postgres psql -U viewer -d document_viewer -c \
  'SELECT source, status, count(*) FROM source_result GROUP BY source, status ORDER BY source, status;'
```

## Test and verify

Run this from the repository root with Java 21 and Docker running. The integration tests provision their own PostgreSQL container and independent HTTP servers on random ports. The Compose application may be stopped for these tests.

```bash
./mvnw -B -ntp clean verify
```

Surefire reports are generated under `target/surefire-reports/`.

The independent suite covers VIN validation, source contract translation, UTC conversion, source-scoped duplicate identity, sorting, empty results, partial failure, both-source failure, response-body timeout, true parallel HTTP requests, concurrent searches, admission control, freshness, snapshot atomicity and metrics. The concurrency test synchronizes the two actual HTTP requests and only releases their responses after both have arrived.

## Observability

```bash
curl -s http://localhost:8080/actuator/health
curl -s http://localhost:8080/actuator/health/readiness
curl -s http://localhost:8080/actuator/metrics/document.search.duration
curl -s 'http://localhost:8080/actuator/metrics/document.source.duration?tag=source:SALES'
docker compose logs --tail=50 app
```

Every API response has an `X-Request-ID` header. Both mock-system requests receive that ID, and the application's logs identify it along with source, status, latency, error code and document count. Low-cardinality metric dimensions avoid recording VIN or individual request IDs as tags.

## AI Collaboration Narrative

The project was developed with a human-directed GenAI workflow. The challenge and repository instructions were provided by the human, who asked for a detailed plan and then instructed the implementation agent to reconsider the stack carefully before coding. The agent checked the local runtime and tooling, compared architectural alternatives, consulted primary documentation, and documented the selected technologies and assumptions in the System Design Document.

The work was divided into an explicit API contract, source adapters, aggregation rules, persistence, client harness and observability. A peer AI agent authored integration tests independently against the contract and acted as a separate verifier. The implementation agent remained responsible for resolving findings and reviewing the final behavior.

A concrete example of the verification loop: the initial integration test run failed while initializing the Spring context because the JDK HTTP client bean and the upstream transport component both had the same default bean name. After correcting that name, the next run exposed a second naming conflict between the custom request filter and Spring MVC's own request-context filter. The implementation agent corrected the two bean identities and the test agent reran the suite. The final independent run passed **51/51 tests** (13 VIN unit and 38 HTTP/PostgreSQL integration invocations), including the real concurrency barrier and rollback test. This is why executable tests against a running application were part of the workflow.

Quality was assessed against the documented requirements and error matrix, and by direct HTTP, database and UI verification of the composed application. Final verification results are recorded below. The human project owner can reproduce the checks, review the implementation, and explain each design decision and its trade-offs.

## Scope and known limitations

This implementation follows the available Scenario D excerpt; additional criteria beyond the supplied final line may require further implementation. The demo uses synthetic metadata, a single dealership, the documented VIN format assumption, small result sets, and a separate fresh upstream lookup for every search. Document preview/download, production authentication/authorization and retention policy require more business requirements. The design documents how to evolve the service when measured traffic or operational requirements warrant greater resilience.

## Verification record

- Independent test agent: 51 tests run, 0 failures, 0 errors, 0 skipped.
- Implementation agent: `./mvnw -B -ntp clean verify` repeated the 51 tests and packaged the executable JAR successfully (19.107 s).
- Docker Compose: application image built and all four services ran. Because an unrelated local Java process already occupied port 8080, the composed app was verified on 8090 using `VIEWER_PORT`.
- `curl`: all seven fixture outcomes matched the documented status codes, document counts and correlation headers. Complete response latency was 0.546 s; single/both-source timeout responses completed in approximately 1.52 s.
- Browser: isolated headless Chromium submitted eight searches (all seven fixture scenarios plus a lowercase VIN), verified source status, result counts, empty/error messages and recovery, and inspected desktop/mobile layouts. No page errors were observed.
- Persistence: 33 snapshots were present before restarting PostgreSQL and the application, and the same 33 remained afterward. Health returned `UP`.
- Synthetic local smoke test: 20 complete searches submitted through 10 concurrent workers all succeeded; p50 0.485 s, p95 0.498 s, max 0.499 s. These measurements describe this fixture workload on the development machine.

### Vehicle dossier extension verification

The human requested a more compelling technical challenge and an original vehicle record service. The extension uses identity quarantine and cross-system revision reconciliation. A peer verifier wrote 18 additional integration cases independently, and exposed a subtle defect in duplicate handling: equivalent SHA-256 hexadecimal strings in different case were treated as a source-ID collision. Normalizing the digest during equality comparison fixed the defect without suppressing genuinely different digests.

- Full clean verify: **69 tests passed** (18 new dossier, 38 original integration, 13 VIN unit).
- Three-source barrier, wrong-VIN quarantine, duplicate/version conflicts, registry failure, legacy compatibility and atomic JSONB snapshot were verified independently.
- Seven dossier fixture searches using curl returned the expected HTTP, availability and integrity states, including the intentional conflict scenario.
- Browser verification loaded the actual GLB, rotated the vehicle, displayed technical specs, displayed conflicting versions, excluded the unrelated vehicle record, and recovered to an error state when all systems failed.

### Vehicle visual gallery verification

- `clean verify`: 81 tests passed (30 dossier integration, 38 original integration, 13 VIN unit).
- The 12 new gallery tests verify source contract ordering, optional/partial photo arrays, invalid path and duplicate category rejection, source isolation, and persistence.
- Browser smoke: exterior, interior, powertrain and 3D appeared in that order; all images loaded, the GLB loaded upon selection and rotated successfully, and a new VIN reset the gallery to exterior. The controls were also checked at a 390px mobile viewport.
