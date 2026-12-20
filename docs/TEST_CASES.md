# Test cases and verification

## Strategy

The verification suite is developed independently from the application code, against the [implementation plan](IMPLEMENTATION_PLAN.md) and the public HTTP contract. All fixtures contain synthetic vehicle identifiers and document metadata.

- `VinTest` runs domain validation without a Spring context or Docker.
- `DocumentViewerIntegrationTest` starts the application on a random port, two source-specific mock servers on independent random ports, and a real PostgreSQL 16.11 instance through Testcontainers. The mock servers implement the JSON contracts independently from the application DTOs. Tests exercise the public HTTP API, assert outbound requests and correlation IDs, and query persisted rows through JDBC.
- Each integration test resets its isolated test database and mock fixtures. Failure tests deliberately inject source errors, delayed responses, malformed JSON, and a PostgreSQL constraint violation.
- The manual end-to-end scenarios exercise the distributed Docker Compose deployment and the browser client against the repository's WireMock fixtures.

## Run the automated tests

Prerequisites are Java 21, the Docker daemon, and access to the Maven dependencies and PostgreSQL container image on the first execution.

```bash
# Unit validation only (Docker optional)
./mvnw -Dtest=VinTest test

# HTTP, database and observability integration tests
./mvnw -Dtest=DocumentViewerIntegrationTest test

# Complete test suite
./mvnw clean verify
```

Maven Surefire writes the individual case results under `target/surefire-reports/`. The integration tests require Docker and fail if the PostgreSQL environment is unavailable.

## Automated test matrix

| ID | Behavior and data | Expected result | Automated test |
|---|---|---|---|
| TC-01 | Valid VIN, lowercase and surrounding whitespace | Trim, uppercase, valid ASCII VIN; normalized VIN reaches both sources | `VinTest.acceptsAsciiVinAndNormalizesCaseAndWhitespace`, `normalizesVinAndMergesBothSourcesWithCorrelationAndPersistence` |
| TC-02 | Invalid length, I/O/Q, non-ASCII and punctuation, blanks | Domain rejection; API 400 `INVALID_VIN`; no upstream requests or snapshot writes | `VinTest.rejectsInvalidVin`, `invalidVinReturns400WithoutAccessingUpstreamsOrDatabase` |
| TC-03 | Different Sales/Service schemas and time-zone offsets | Correct normalized metadata, mapped type codes, UTC timestamp | `normalizesVinAndMergesBothSourcesWithCorrelationAndPersistence` |
| TC-04 | New upstream category | `OTHER` type while preserving document | `deduplicatesWithinSourceOnlyAndUsesStableOrderForEqualDates` |
| TC-05 | Same document ID in both systems | Both documents remain, with distinct source-qualified IDs | `deduplicatesWithinSourceOnlyAndUsesStableOrderForEqualDates` |
| TC-06 | Duplicate ID in Sales payload, including conflicting metadata at equal timestamp | Most recent version retained; first version retained on an exact timestamp tie; source count matches unique documents; duplicate counter increments | `deduplicatesWithinSourceOnlyAndUsesStableOrderForEqualDates` |
| TC-07 | Unsorted input and equal timestamps across sources | Sort descending by UTC timestamp, ascending by source and source document ID on ties | `deduplicatesWithinSourceOnlyAndUsesStableOrderForEqualDates` |
| TC-08 | Both sources return documents | 200 `COMPLETE`, merged list, one GET to each source with the normalized VIN | `normalizesVinAndMergesBothSourcesWithCorrelationAndPersistence` |
| TC-09 | Either source returns an empty array, other source returns a document | 200 `COMPLETE`, accurate source counts and document list | `successfulEmptySourceDoesNotMakeResultPartial` |
| TC-10 | Both return empty arrays | 200 `COMPLETE`, empty list, two successful source results persisted | `bothSuccessfulEmptySourcesReturnCompleteSearch` |
| TC-11 | Sales 500 / Service healthy; Sales healthy / Service 503; healthy source empty | 200 `PARTIAL`, healthy documents preserved, stable error code, no retry and no upstream error body exposure | `isolatesHttpErrorsAndPreservesHealthySourceWithoutRetry`, `emptyHealthySourceAndHttpFailureReturnPartialWithNoDocuments` |
| TC-12 | Sales stalls after response headers; Service stalls before headers | 200 `PARTIAL`, `UPSTREAM_TIMEOUT`, healthy documents retained, including the empty case; next search recovers | `timeoutWhileReadingBodyRetainsHealthyDocumentsAndNextSearchRecovers`, `timeoutBeforeHeadersWithEmptyHealthySourceStillReturnsPartial` |
| TC-13 | Two HTTP failures, timeout plus HTTP failure | 502 `FAILED`, both source outcomes and empty documents | `bothHttpFailuresReturn502AndSaveFailedSnapshot`, `timeoutPlusHttpErrorReturns502` |
| TC-14 | Both sources stall before headers | 504 `FAILED`, both sources `TIMEOUT`, zero documents | `bothTimeoutsReturn504AndSaveFailedSnapshot` |
| TC-15 | Corrupt or trailing JSON, absent/null list, wrong field type, missing/blank fields, invalid timestamp, valid and invalid records in one response | 200 `PARTIAL`, source marked `ERROR` / `UPSTREAM_INVALID_RESPONSE`; healthy documents retained and invalid source discarded in full | `invalidPayloadFailsEntireSourceAndRetainsOtherSource`, `servicePayloadWithInvalidTimestampAlsoFailsItsSource` |
| TC-16 | Both upstream stubs block replies until both requests reach a shared latch | 200 `COMPLETE`; both calls must begin before either reply, no dependency on a millisecond execution-speed threshold | `bothHttpRequestsArriveBeforeEitherUpstreamReturns` |
| TC-17 | Complete, partial and failed searches | PostgreSQL snapshot has correct request ID, VIN, overall status, two source rows, error/count/duration values and matching normalized document metadata/UTC timestamps | `assertSavedSnapshot` in result tests |
| TC-18 | PostgreSQL constraint violation while inserting a Service document | 503 `PERSISTENCE_UNAVAILABLE`; no search, source or document records remain; failure counter increments | `writeFailureRollsBackEntireSnapshotAndReturns503` |
| TC-19 | Two concurrent HTTP requests for the same VIN | Distinct search and request IDs, two independent snapshots, four source rows, four document rows, no overwrite | `sameVinConcurrentRequestsCreateDistinctSnapshots` |
| TC-19b | Two searches occupy the configured concurrent capacity, then a third arrives | 503 `SEARCH_BUSY`, no additional upstream calls or persistence; subsequent requests succeed after capacity is released | `rejectsExcessSearchesWithoutStartingUpstreamCallsAndReleasesCapacity` |
| TC-21 | Change mock content and search the same VIN again | Both sources are contacted again, fresh results returned, first snapshot preserved | `repeatedSearchFetchesFreshDocumentsAndPreservesPreviousSnapshot` |
| TC-23 | Search success, partial response, persistence error | Valid request ID in response and each upstream call, cache control `no-store`, Actuator counters/timers classified by source and status | `normalizesVinAndMergesBothSourcesWithCorrelationAndPersistence`, `exposesSearchAndUpstreamMetricsByOutcome`, `writeFailureRollsBackEntireSnapshotAndReturns503` |

Integration method names belong to `DocumentViewerIntegrationTest` unless the table identifies `VinTest`.

The concurrency test deliberately holds two upstream replies until a shared latch reaches zero. A sequential implementation cannot receive the first response before it starts the second request, so it cannot return the expected complete result before the upstream deadline. The timeout tests hold upstream replies until the API has responded, including a case where response headers have arrived but the body has stalled. Each client call also has a finite test-side timeout so a regression cannot hang the test suite indefinitely.

## Manual end-to-end checks

Start the deployment using the README instructions. Open the browser client at the application URL and verify the following fixture scenarios through both the UI and the API.

| ID | VIN or action | Expected result |
|---|---|---|
| TC-22a | `TEST1234567890123` | HTTP 200 complete, four documents from both sources in one list |
| TC-22b | `TEST1234567890124` | HTTP 200 complete, empty state |
| TC-22c | `TEST1234567890125` | HTTP 200 partial, Service documents with Sales unavailable |
| TC-22d | `TEST1234567890126` | HTTP 200 partial, Sales documents with Service timeout; loading state visible |
| TC-22e | `TEST1234567890127` | HTTP 502 failed, both sources unavailable |
| TC-22f | `TEST1234567890128` | HTTP 504 failed, both sources timed out |
| TC-22g | `INVALID` | API 400 invalid VIN; browser form provides validation feedback |
| TC-22h | Search a complete fixture after a failed or partial search | Results replace the previous state; search is usable again |
| TC-20 | Save a search result, restart application and database, then query its search ID in PostgreSQL | Persisted snapshot remains available through the database volume |
| TC-24 | Issue concurrent valid searches and observe timers and HTTP outcomes | Record actual response times and failures; verify the application is still usable after calls complete |

Example API checks using the repository's synthetic VINs:

```bash
for vin in TEST1234567890123 TEST1234567890124 TEST1234567890125 TEST1234567890126 TEST1234567890127 TEST1234567890128 INVALID
do
  curl -sS -i "http://localhost:8080/api/v1/vehicles/$vin/documents"
done
```

Additional operational checks:

```bash
curl -sS http://localhost:8080/actuator/health
curl -sS http://localhost:8080/actuator/metrics/document.search.duration
curl -sS 'http://localhost:8080/actuator/metrics/document.source.duration?tag=source:SALES'
```

## Verification record

The independent verification run on 19 December 2026 used Java 21, Maven Wrapper, Docker Desktop and PostgreSQL 16.11 Alpine.

| Run | Observed result | Resolution |
|---|---|---|
| Initial integration suite | `BeanDefinitionOverrideException`: the application component and HTTP client configuration declared the same bean name (`upstreamHttpClient`); all 35 integration cases were blocked at application startup | Renamed the JDK HTTP client bean to `javaHttpClient`, retaining type-based injection |
| Full suite after first fix | `BeanDefinitionOverrideException`: the application filter used `requestContextFilter`, which collided with Spring MVC auto-configuration; 13 VIN unit cases passed, 35 integration cases remained blocked | Gave the application filter the explicit bean name `documentRequestContextFilter` |
| Full suite after both fixes and expanded regression coverage | 51 tests, 0 failures, 0 errors, 0 skips; `BUILD SUCCESS` | Verified the fixed application startup and all automated scenarios above |

Final Maven command and result:

```text
$ ./mvnw test
Tests run: 38, Failures: 0, Errors: 0, Skipped: 0 -- DocumentViewerIntegrationTest
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0 -- VinTest
Tests run: 51, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 13.272 s
```

The automated run provides evidence of source-level concurrency, partial failure isolation, deadlines before headers and during body consumption, independent persistence for concurrent searches, capacity recovery, PostgreSQL transaction rollback, and metrics.

The implementation agent repeated `./mvnw -B -ntp clean verify` (51 passed, 19.107 s) and verified the composed system on local port 8090, as port 8080 was already occupied:

| Check | Observed result |
|---|---|
| Docker Compose build/run and mock HTTP contracts | All four services ran; health and readiness returned UP |
| curl fixture cases | 200 complete (4 documents), 200 empty (0), 200 partial Sales error (2), 200 partial Service timeout (2), 502 both error (0), 504 both timeout (0), 400 invalid VIN |
| Correlation/cache headers and metrics | Correct request ID in header and body, Cache-Control no-store, search timer counts and status tags |
| Browser test | Eight form submissions; complete, empty, partial, timeout, both failures, invalid, lowercase VIN; expected rows, messages, source statuses, no page errors; desktop/mobile inspected |
| Database restart | 33 search snapshots before and after restarting DB and application; health UP |
| Local latency smoke | 20 complete queries, 10 workers, all successful; p50 0.485 s, p95 0.498 s, max 0.499 s |

The restart and measurements used synthetic data. Production throughput and percentile latency require a workload representative of the deployment environment.

## Vehicle Dossier extension

The extension suite exercises `GET /api/v1/vehicles/{vin}/dossier` with three independent HTTP mock servers and a real PostgreSQL instance. The original `/documents` test suite is retained. Reported SHA-256 metadata is synthetic and the tests check reconciliation of those reported values.

```bash
./mvnw -Dtest=DossierIntegrationTest test
./mvnw clean verify
```

| ID | Scenario | Expected result | Automated test |
|---|---|---|---|
| DS-01 | Normalized VIN, authoritative factory profile and same key/revision/digest across Sales, Service, Registry (mixed hex case) | 200 COMPLETE, VERIFIED, exact profile, one MATCHED version retaining all three references; three request IDs correlated | `combinesFactoryIdentityAndMatchingVersionsFromAllThreeSources` |
| DS-02 | Each mock holds its response until all three have received a request | 200 COMPLETE; three-way latch reaches zero, confirming parallel outbound requests | `startsAllThreeHttpRequestsBeforeAnyUpstreamReplies` |
| DS-03 | Matching documents, two foreign VINs and one absent VIN in Sales, foreign VINs in Service and Registry | Healthy records preserved, source/reason counts aggregated, REVIEW_REQUIRED; source-qualified IDs, titles and foreign VINs from quarantined records absent from response and persisted dossier | `quarantinesForeignAndMissingVinDocumentsWithoutLeakingMetadata` |
| DS-04 | Two competing new revision digests, one replicated variant and an older shared version | Both latest variants and older revision retained; CONFLICT and REVIEW_REQUIRED; REVISION_CONFLICT issue | `preservesOlderVersionAndBothConflictingLatestVariants` |
| DS-05 | Same digest at two different revisions | Separate versions, SINGLE group and VERIFIED integrity; no revision conflict | `sameDigestAcrossDifferentRevisionsRemainsSeparateVersionsWithoutConflict` |
| DS-06 | Same source ID, same logical key/revision/digest, uppercase and lowercase hex encodings, newer metadata | One document, newer metadata retained, no false collision, VERIFIED integrity | `equivalentDigestSpellingInDuplicateSourceIdKeepsNewestCopyWithoutFalseConflict` |
| DS-07 | Same source ID with different digests | Reject both ambiguous copies, preserve other source records, SOURCE_ID_COLLISION and REVIEW_REQUIRED | `conflictingLinkageUnderSameSourceIdQuarantinesItsCopiesBeforePersistence` |
| DS-08 | Missing logical metadata, zero or wrong-type revision, blank key, short or non-hex digest | Matching-VIN documents retained with individual UNLINKED groups; UNLINKED_DOCUMENT counts and UNVERIFIED integrity | `missingOrMalformedLinkageRemainsUnlinkedWithoutLosingMatchingVinDocuments` |
| DS-09 | Registry profile belongs to a different VIN while its child document claims the requested VIN | Entire Registry result rejected, profile null, ERROR / UPSTREAM_VIN_MISMATCH, VIN_MISMATCH issue and REVIEW_REQUIRED; foreign profile and documents absent from snapshot | `contradictoryFactoryVinInvalidatesEntireRegistryIncludingItsDocuments` |
| DS-10 | Healthy dossier followed by Registry 503 | Fresh PARTIAL / UNVERIFIED result, profile null, no stale profile; previous snapshot retained | `registryOutageUsesFreshUnverifiedSnapshotInsteadOfStaleFactoryProfile` |
| DS-11 | Registry timeout and conflicting metadata from Sales/Service | 200 PARTIAL, CONFLICT and REVIEW_REQUIRED take precedence over the unverified Registry state | `registryTimeoutPreservesConflictsAndReviewTakesPrecedenceOverUnverified` |
| DS-12 | Registry returns an external model reference | Registry source ERROR / UPSTREAM_INVALID_RESPONSE, 200 PARTIAL / UNVERIFIED, unsafe reference absent | `invalidRegistryModelReferenceDoesNotReachClient` |
| DS-13 | All three upstreams return 5xx responses | 502 FAILED, three source error statuses, UNVERIFIED, persisted failed dossier | `threeHttpFailuresReturnFailedDossierWithSourcesAndSnapshot` |
| DS-14 | All three upstreams stall | 504 FAILED, three TIMEOUT statuses persisted | `threeTimeoutsReturn504WithAllSourceStatusesPersisted` |
| DS-15 | Invalid VIN | 400 INVALID_VIN, zero upstream calls and no snapshot | `invalidDossierVinMakesNoUpstreamCallsAndDoesNotPersist` |
| DS-16 | Legacy search using original fixture schema | 200 COMPLETE, two sources, original response fields, no Registry call and null dossier column | `legacySearchStillAcceptsOriginalContractsAndNeverContactsRegistry` |
| DS-17 | Legacy search with explicitly foreign VIN from Sales | Sales source rejected in full with UPSTREAM_VIN_MISMATCH, healthy Service retained, no Registry call, foreign metadata absent | `legacySearchRejectsSourceThatExplicitlyReturnsForeignVin` |
| DS-18 | PostgreSQL document insertion failure during dossier transaction | 503 PERSISTENCE_UNAVAILABLE, zero residual snapshot, source or document rows | `documentWriteFailureRollsBackNewDossierAndAllSourceRows` |

The common dossier persistence assertion compares JSONB vehicle, integrity status, issues and groups against the HTTP response, checks every source row and verifies that the persisted document IDs match the accepted records. Unverified and failed responses are persisted using the same transaction as complete responses.

The existing `document.source.duration` metric measures the HTTP and parsing outcome for each upstream. A response accepted at that boundary can be rejected during subsequent VIN or linkage reconciliation. The separate `document.dossier.integrity` counter tracks the resulting integrity classification by status.

### Extension verification record (20 December 2026)

- The first targeted run passed 16 dossier tests against the three HTTP stubs and PostgreSQL.
- Independent review identified a reconciliation edge case in duplicate source IDs. Equivalent uppercase and lowercase encodings of the same SHA-256 digest were compared as case-sensitive strings by the source-ID collision check. The added regression test reproduced an incorrect `REVIEW_REQUIRED` result, with the document quarantined. A separate test confirmed that a genuine digest conflict under the same source ID remained quarantined.
- The implementation normalized digest representation before comparing duplicate source IDs. The full suite then verified both the false-collision regression and genuine collision behavior, including the original 51 tests.

```text
$ ./mvnw -B -ntp clean verify
Tests run: 18, Failures: 0, Errors: 0, Skipped: 0 -- DossierIntegrationTest
Tests run: 38, Failures: 0, Errors: 0, Skipped: 0 -- DocumentViewerIntegrationTest
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0 -- VinTest
Tests run: 69, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 20.265 s
```

The final automated run covers both API routes, three-source parallelism, integrity and identity reconciliation, source-ID collision isolation, backward compatibility, dossier JSONB storage and transaction rollback. Compose deployment, browser review and curl fixture checks are tracked in the extension submission narrative.

### Vehicle gallery regression cases

The Registry photo references are optional and restricted to local category-specific assets. The public vehicle profile and stored dossier must retain the canonical gallery ordering. Browser rendering of the photos followed by the existing 3D presentation is verified through the UI.

| ID | Scenario | Expected result | Automated test |
|---|---|---|---|
| DS-19 | Registry supplies powertrain, exterior and interior photo entries in shuffled order | 200 COMPLETE / VERIFIED, canonical exterior/interior/powertrain order, exact local URLs, unchanged modelAsset; the stored dossier matches the response | `vehiclePhotosFollowCanonicalOrderAndArePersistedWithFactoryProfile` |
| DS-20 | Registry omits photos or supplies an empty photo array | Factory profile remains valid, photos is an empty array, existing 3D model reference retained | `registryWithoutPhotosRemainsBackwardCompatibleWithEmptyGallery` |
| DS-21 | External URL, category/path mismatch, duplicate category, unknown category, URL suffix, null URL, non-array photo object or null photo field | Registry source ERROR / UPSTREAM_INVALID_RESPONSE, 200 PARTIAL / UNVERIFIED, profile and Registry documents absent; healthy source preserved and invalid URL absent from the persisted dossier | `rejectsEntireRegistryResponseContainingInvalidOrDuplicatePhotoReference` |
| DS-22 | Registry supplies interior and powertrain photos only, in reverse order | 200 COMPLETE / VERIFIED, only available categories are returned in canonical order; persisted dossier matches the response | `registryWithPhotoSubsetKeepsOnlyAvailableCategoriesInCanonicalOrder` |

The independent gallery run on 20 December 2026 passed its initial 10 targeted cases. Two additional cases covered a valid photo subset and an explicit null photo field. The complete regression run then passed all 81 test invocations, including the original 69:

```text
$ ./mvnw -B -ntp clean verify
Tests run: 30, Failures: 0, Errors: 0, Skipped: 0 -- DossierIntegrationTest
Tests run: 38, Failures: 0, Errors: 0, Skipped: 0 -- DocumentViewerIntegrationTest
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0 -- VinTest
Tests run: 81, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 20.462 s
```
