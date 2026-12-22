# Unified Document Viewer — System Design

## Vehicle dossier extension

The implementation now also offers a three-source vehicle dossier with an independently mocked factory registry, interactive 3D profile and cross-system document integrity reconciliation. See [Dossier Extension](DOSSIER_EXTENSION.md) for its algorithms, scope, evidence and demonstration. The original two-source endpoint remains the baseline for the challenge.

## 1. Problem and scope

A dealership employee needs to find the documents associated with a vehicle without separately searching Sales and Service systems. The selected service layer is the **backend**: a REST API integrating two real HTTP mock servers and storing each completed search in a persistent relational database. A small browser-based client harness demonstrates the search flow.

The supplied Scenario D excerpt ends during requirement 3. The design implements the available requirements and records assumptions explicitly.

| Requirement | Implementation |
|---|---|
| Unified Search | One VIN input and GET /api/v1/vehicles/{vin}/documents |
| Parallel Data Aggregation | Start both external calls before awaiting either result |
| Aggregated View | One normalized, sorted list with source status and provenance |
| Backend implementation | REST contract, transactional PostgreSQL snapshots, HTTP client harness |
| Future readiness | Bounded search concurrency, deadlines, source isolation, telemetry, modular code |

### Assumptions

- This demo uses synthetic data for a single dealership. It searches one VIN at a time.
- Normalize VIN by trimming and uppercasing; accept exactly 17 ASCII letters/digits excluding I, O and Q. Market-specific checksum and WMI validation require a business contract.
- The upstream contracts return document metadata. A successful empty array means no documents; every other unexpected HTTP status or invalid payload is a source error. Document contents/preview/download require further requirements.
- A document ID is unique within its source. Duplicate source/ID pairs keep the newest timestamp; an exact timestamp tie keeps the first payload record. Sort newest first, then source and source ID.
- A successful search queries both sources afresh. Failed sources may be retried through a new search. Partial results disclose their completeness.
- A snapshot is persisted for each accepted search, including upstream failures. If database persistence fails, the API returns a 503. Invalid VINs and overloaded requests are rejected before contacting upstreams. Local snapshots have no automatic expiry.
- The baseline uses small bounded fixture datasets. Authentication, tenant-specific authorization and retention policy require production requirements.

## 2. Technology decisions

The key workload is I/O-bound HTTP fan-out followed by a small relational write. The design prioritizes predictable execution and testable boundaries, with a simple setup for reviewers.

| Choice | Justification and trade-off |
|---|---|
| Java 21 + Spring Boot 3.5 | Java is installed locally and its long-term-support release provides records, mature concurrency primitives and type-safe integration models. Spring MVC, JDBC, validation configuration and Actuator share one maintained framework. Startup/memory overhead is acceptable for a server workload. Spring Boot 3.5.16 is explicitly pinned and is compatible with Java 21. |
| JDK HttpClient and CompletableFuture | Native asynchronous calls express parallel fan-out with two futures, a reusable client, configured connect timeout and explicit per-source deadline. Avoids an additional reactive programming stack. Spring MVC's bounded request concurrency can wait for two async results; WebFlux could be justified with a fully reactive data layer and much higher concurrent traffic. |
| PostgreSQL 16 + Spring JDBC | Persistent snapshots, transactions, foreign keys, composite uniqueness and timestamp types fit the relational result model. JDBC exposes the small set of SQL writes clearly. JPA would add entity lifecycle machinery, and a document store would complicate relational invariants. SQLite would simplify one-machine setup but provides a less representative concurrent server-side write model. |
| Flyway | Versioned SQL migrations initialize a clean database and support repeatable deployments. |
| WireMock | Independently configurable HTTP systems expose distinct schemas, realistic status codes and delays. No dependency on a live dealership or credentials. |
| JUnit, Spring Boot Test, Testcontainers | Verify the public HTTP boundary and PostgreSQL semantics against actual infrastructure. An HTTP synchronization barrier establishes concurrency without a timing-only assertion. |
| Micrometer + Actuator | Built-in JVM/service health and instrumentable request/source metrics. Structured application logs and request IDs support troubleshooting without running additional monitoring infrastructure for this exercise. |
| HTML/CSS/JavaScript | A same-origin client harness with no framework build step; shows the complete backend journey without adding a second full service. |
| Maven Wrapper + Docker Compose | Pinned application dependencies, reproducible commands and local orchestration for backend, PostgreSQL and the two mock APIs. |

TypeScript with Node.js and a lightweight web framework would also handle async I/O efficiently, with a smaller startup footprint. Python/FastAPI would offer rapid development and schema validation. Java is chosen here for its available runtime, strongly typed source contracts, native async HTTP client, transaction boundary and integration testing ecosystem. Runtime latency and concurrency behavior are verified through automated integration tests and live deployment checks rather than assuming one language is universally faster.

Primary implementation references:
- [Spring Boot 3.5 system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html)
- [Java 21 HttpClient API](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/HttpClient.html)
- [Spring JDBC reference](https://docs.spring.io/spring-framework/reference/data-access/jdbc/core.html)

## 3. Architecture

```mermaid
flowchart LR
    U[Dealership employee] --> C[Browser harness / curl]
    C --> API[Spring MVC REST controller]
    API --> A[Document aggregation service]
    A -->|Async HTTP| S[Sales adapter]
    A -->|Async HTTP| V[Service adapter]
    S --> MS[WireMock Sales API]
    V --> MV[WireMock Service API]
    A --> M[Merge and sort]
    A --> R[Snapshot repository]
    R --> DB[(PostgreSQL)]
    API --> O[Logs / Actuator / Micrometer]
    A --> O
    S --> O
    V --> O
```

| Component | Responsibility |
|---|---|
| REST controller | Normalize/validate VIN, assign request ID, map domain status to HTTP, prevent HTTP caching |
| Aggregation service | Admit bounded concurrent searches, dispatch both adapters, merge results, persist snapshots |
| Sales & Service adapters | Build source-specific URLs and map each JSON schema to common metadata |
| HTTP transport | Reuse connections, apply time limits, convert transport/contract failures into typed source results |
| Domain | Source status, overall status, document identity and result invariants |
| Repository | Atomic persistence across search, sources and documents |
| Mock systems | Synthetic, deterministic source responses and fault scenarios |
| Client harness | Input, progress, unified list, empty/partial/failed states |

## 4. Data flow and resilience

```mermaid
sequenceDiagram
    actor User
    participant API
    participant Aggregator
    participant Sales
    participant Service
    participant DB
    User->>API: GET /api/v1/vehicles/{vin}/documents
    API->>API: Normalize and validate VIN
    API->>Aggregator: Search
    par Sales async request
        Aggregator->>Sales: GET /sales/vehicles/{vin}/documents
        Sales-->>Aggregator: Data or source failure
    and Service async request
        Aggregator->>Service: GET /service/records?vin={vin}
        Service-->>Aggregator: Data or source failure
    end
    Aggregator->>Aggregator: Normalize, deduplicate, sort and classify
    Aggregator->>DB: Atomic snapshot transaction
    DB-->>Aggregator: Commit
    Aggregator-->>API: Search result
    API-->>User: Status, source summary, documents
```

Parallel network latency is approximately the slower source latency plus orchestration and persistence overhead. The default source deadline is 1.5 s, with a separate connect timeout of 500 ms. The asynchronous transport applies an overall deadline to receipt and mapping, and attempts cancellation on timeout. A maximum of 32 admitted searches per instance bounds the immediate fan-out to two calls per search; a saturated instance returns 503. Container resources and database connection pool are configured independently. No database transaction is held while waiting for external HTTP calls.

| Source results | API status | Search status |
|---|---|---|
| Both successful (including empty arrays) | 200 | COMPLETE |
| Exactly one successful | 200 | PARTIAL |
| Both failed, at least one non-timeout | 502 | FAILED |
| Both timed out | 504 | FAILED |
| Invalid VIN | 400 | INVALID_VIN |
| Persistence unavailable | 503 | PERSISTENCE_UNAVAILABLE |
| Search admission capacity exhausted | 503 | SEARCH_BUSY |

The partial flag remains explicit even if the successful source is empty. Source errors use stable codes, without forwarding raw upstream response bodies to clients. Cached historical snapshots are retained for auditing and aren't substituted for a newly requested search.

## 5. API contract and data model

See [OpenAPI](openapi.yaml). Each result contains a generated search ID, request ID, normalized VIN, searched-at timestamp, overall status, source summaries (`SALES` and `SERVICE` for `/documents`, plus `REGISTRY` for `/dossier`) and one consolidated document list. The public document ID is source-qualified; the underlying source document ID is available separately. Timestamps are normalized to UTC.

```mermaid
erDiagram
    SEARCH_SNAPSHOT ||--|{ SOURCE_RESULT : contains
    SOURCE_RESULT ||--o{ DOCUMENT_SNAPSHOT : returns
    SEARCH_SNAPSHOT {
        uuid id PK
        uuid request_id UK
        varchar vin
        varchar status
        timestamptz searched_at
        bigint duration_ms
        jsonb dossier "nullable; V2 extension"
    }
    SOURCE_RESULT {
        uuid search_id PK, FK
        varchar source PK "SALES, SERVICE, REGISTRY"
        varchar status
        varchar error_code
        int document_count
        bigint duration_ms
    }
    DOCUMENT_SNAPSHOT {
        uuid search_id PK, FK
        varchar source PK, FK
        varchar source_document_id PK
        varchar title
        varchar type
        timestamptz created_at
    }
```

A snapshot, its source results (two for `/documents`, three for `/dossier`), their deduplicated document metadata, and (when applicable) the `dossier` JSONB payload (`V2__vehicle_dossier.sql`) are written in one transaction. Composite source/document keys protect identity. A `(vin, searched_at DESC)` index supports history investigation. Independent searches for the same VIN create separate snapshots, preserving each result without races or shared mutable records.

## 6. Observability and future development

- Request ID is generated by the backend, returned in the response and propagated in outbound headers. Application logs record source status, counts, elapsed time and stable error codes. Avoid logging VIN and raw source payload.
- Micrometer records search latency/count, per-source latency/failure, duplicate count and persistence failures with low-cardinality tags. Actuator exposes health and metrics for local inspection; DB health contributes to readiness, source failures are represented separately.
- A single backend instance can scale horizontally because client requests do not depend on session state. PostgreSQL capacity and upstream limits constrain aggregate traffic. Tune admission limits, connection pool, indexes and resource budgets with measured load.
- Production integration should define source page size and payload limits, tenant boundaries, retention, authentication, document authorization and transport security. Based on operational data, consider per-source bulkheads/circuit breakers, selective retries within a deadline, OpenTelemetry tracing and central metrics.
- Snapshot growth is proportional to searches and returned metadata. A retention/archival strategy needs ownership and policy.

## 7. Deployment and verification

### Local and cloud deployment

- **Local (`compose.yaml`):** Orchestrates the Spring Boot backend, PostgreSQL 16, and three independent WireMock containers (`sales`, `service`, `registry`) bound to loopback ports.
- **Public cloud demo (`render.yaml`, `deploy/Dockerfile`):** Runs on Render (Singapore) with a managed PostgreSQL 16 database on Render's private network, Cloudflare DNS CNAME, and Render HTTPS termination at `https://vehicle-viewer.trustwowdev.io.vn`. The cloud container packages the same Spring Boot JAR alongside a lightweight WireMock process serving the three logical mock API contracts, with tighter free-tier concurrency limits (`MAX_CONCURRENT_SEARCHES=8`, Hikari pool size `4`) and tuned timeouts for constrained CPU.

### Verification

The independently authored [test cases](TEST_CASES.md) define expected behavior at HTTP and persistence boundaries. Automated tests (`./mvnw clean verify`) cover validation, normalization, source ID collisions, duplicates, ordering, parallel calls (verified via an HTTP synchronization barrier), partial and complete failures, timeouts, transactional integrity, and three-source dossier reconciliation. Both the local Docker Compose topology and the public HTTPS cloud deployment were verified across all fixture scenarios; commands and results are recorded in [README.md](../README.md).

## 8. GenAI collaboration during design

I used GenAI tools as a design and verification partner while retaining ownership of the architecture, requirements, and final decisions:

- **Stack and architecture review:** I supplied the Scenario D challenge, requested a comparative assessment of backend stacks (Java/Spring MVC vs. Node.js/TypeScript vs. Python/FastAPI), cross-checked primary documentation, and finalized the decision to use Java 21, Spring Boot 3.5, native `HttpClient` + `CompletableFuture`, and Spring JDBC with Flyway. Ambiguous areas in the prompt were surfaced and recorded explicitly under *Assumptions*.
- **Contract-driven implementation and independent verification:** Implementation was guided by the OpenAPI contract and written acceptance criteria. I separated test-case authoring from implementation, ran the full integration suite against real PostgreSQL (Testcontainers) and HTTP mocks, reproduced and fixed edge cases (including cloud free-tier cold-start and timeout tuning), and documented the measured verification results in [README.md](../README.md).
