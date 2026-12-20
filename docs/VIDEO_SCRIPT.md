# Video presentation guide (7 minutes 45 seconds)

This is a suggested recording script. Use your own introduction and explain the decisions in your own words.

| Time | What to show and explain |
|---|---|
| 00:00–00:35 | Introduce yourself and Scenario D. The dealership user needs a single VIN search across Sales, Service and the original factory registry. |
| 00:35–02:00 | Show the System Design architecture and sequence diagram. Explain selecting the backend, Java 21/Spring MVC, JDK asynchronous HTTP and PostgreSQL. Explain independent source adapters and the absence of a transaction during network calls. |
| 02:00–03:15 | Walk through DocumentAggregationService, three adapters, bounded parallel calls, typed source results, VIN quarantine, revision and reported digest reconciliation, and atomic search snapshots. Show the actual migration and REST contract. |
| 03:15–05:15 | Demonstrate TEST1234567890123, review the exterior, interior and electric powertrain photos, then rotate the 3D model and review factory specs. Search TEST1234567890129: all three sources respond, one wrong VIN is excluded, duplicate versions retain provenance, and conflicting revision 2 is flagged. Use the DB snapshot and a partial result to explain auditability. |
| 05:15–06:45 | Explain the AI collaboration: initial requirements, design comparison, separation of implementation and independent tests, two Spring context bean conflicts and the SHA-256 case-sensitivity bug found by the independent verifier, with 81 passing tests after fixes. Show the barrier test and test reports. |
| 06:45–07:30 | Discuss lessons: real HTTP concurrency, empty vs partial, database consistency, source fault isolation and tests that exercise production wiring. Discuss assumptions and planned production evolution. |
| 07:30–07:45 | Show the README, design document and reproducible commands. Conclude. |

## Prepare before recording

1. Start Docker Compose and wait for health to be UP.
2. Open the browser harness and architecture diagram.
3. Prepare a terminal with a completed test run and a separate terminal for curl/database queries.
4. Rehearse each synthetic VIN and verify the output.
5. Personal introduction, spoken explanation and reflections should be your own.

Use the actual verification record from the README. The video is a separate submission artifact to be recorded by the candidate.
