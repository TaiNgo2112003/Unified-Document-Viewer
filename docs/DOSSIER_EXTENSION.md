# Vehicle dossier extension — implemented design

The original document search remains a supported API. The extended VIN search introduces a mocked Vehicle Registry, authoritative for the vehicle's factory identity and specification. The registry provides a synthetic factory record, an illustrative 3D model reference, powertrain, dimensions, trim, manufacturing details and a list of original document metadata.

## Technical focus: identity and document reconciliation

A dealership's distributed systems can disagree. A successful HTTP response by itself does little to establish that a record belongs to the requested vehicle or that two records represent the same revision.

Procedure:

1. Dispatch Sales, Service and Registry HTTP calls concurrently within the existing deadline and bounded admission policy.
2. Require a normalized matching VIN from each document in the extended contract. An absent or mismatched VIN is quarantined from the consolidated view. Record the source and reason/count without leaking metadata about the unrelated vehicle.
3. Treat Registry as authoritative for factory specifications. A contradictory registry VIN invalidates that profile; a metadata outage creates an explicit unverified state.
4. Reconcile verified document records by a cross-system logical document key, positive revision and reported SHA-256 digest. The digest describes a fixture's reported content identity; actual document bytes would be required to independently verify it.
5. A shared key/revision/digest is one version with all source references. Different digests for the same key and revision are a conflict; retain the variants and require review. An older revision never replaces a newer one; a newer conflicting revision never silently falls back to an older revision. Missing reconciliation metadata remains explicitly unlinked.
6. Provide separate completeness and integrity status. A request with two healthy document sources and a conflicting record is still a successful HTTP exchange, but its integrity state requires review.
7. Persist a single transactional snapshot of accepted metadata, source outcomes, registry profile and reconciliation evidence. Keep legacy two-source API and original tests reproducible.

## Illustrative scenario

- Registry confirms VIN TEST1234567890129 and returns the factory profile.
- Sales and Service both have a copy of delivery certificate revision 1, identical digest. The consolidated group retains both references.
- Sales and Service report different content digests for revision 2 of another document. The UI exposes the competing versions and a review warning.
- A source accidentally sends a record from another VIN. Its title, IDs and content are never included in the display.

The extension must make this scenario reproducible with synthetic fixtures and independent tests at the HTTP and database boundaries. No real OEM integration is claimed.

## Implementation and demonstration

The original /documents route continues to serve the challenge baseline. The new /dossier route is used by the browser and includes the three source outcomes, vehicle profile, accepted documents, integrity status, issue summaries, and reconciliation groups. The legacy route rejects an entire source that explicitly returns a mismatched VIN; missing VIN metadata is supported for its older contract.

The registry data and Aster Concept GT identity are synthetic. A local GLB model is rendered interactively with model-viewer 4.4.0. The actual model is [Khronos Car Concept](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/CarConcept), licensed CC BY 4.0, model and textures by Eric Chadwick / Darmstadt Graphics Group GmbH. See the included attribution; the source logos do not imply endorsement.

- Search TEST1234567890123 for a complete, verified factory profile and six accepted document records.
- Search TEST1234567890129 for the integrity incident. The expected result is HTTP 200 and COMPLETE for all three successful source calls, REVIEW_REQUIRED for identity/version integrity, six accepted records, and two issue summaries. Delivery certificate copies form one matched version. Registration revision 2 has two reported digests and revision 1 remains visible as historical evidence.
- The registry's stored JSONB profile and issue/group evidence are written in the existing snapshot transaction. Quarantined metadata is excluded from both response and document snapshots.
- This evaluates *reported* document identity and digest agreement. Downloading and independently hashing the actual file contents requires a binary document contract and is a future extension.

## Extended architecture

```mermaid
flowchart LR
    UI[VIN search and interactive dossier] --> API[REST API]
    API --> FAN[Bounded parallel fan-out]
    FAN --> SALES[Sales API]
    FAN --> SERVICE[Service API]
    FAN --> REGISTRY[Vehicle Registry API]
    SALES --> CHECK[VIN binding and source ID checks]
    SERVICE --> CHECK
    REGISTRY --> CHECK
    CHECK --> GROUP[Logical key / revision / digest reconciliation]
    CHECK --> QUARANTINE[Issue codes and counts]
    GROUP --> SNAPSHOT[(Atomic PostgreSQL snapshot)]
    QUARANTINE --> SNAPSHOT
    GROUP --> UI
```

The existing asynchronous HTTP transport is shared by the three adapters. The public source timer records transport and parse status; semantic acceptance and quarantine are tracked in the integrity status counter, source summaries and logs. Linked identities and reported digests are constrained by the source contract. Runtime authorization and independent cryptographic verification of file bodies remain separate requirements.
