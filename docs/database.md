# PostgreSQL data design • v1

[Executable DDL and indexes](../backend/src/main/resources/db/migration/V1__loco.sql) are the field dictionary and source of truth. PostgreSQL 17 with btree_gist. Apply once using Flyway to a new dedicated database. Use a migration role separate from runtime. Local synthetic services are loaded separately. Production network data and user accounts are never seeded.

```mermaid
erDiagram
 ACCOUNT ||--o{ DEVICE : registers
 DEVICE ||--o{ LOGIN_SESSION : authenticates
 ACCOUNT ||--o{ CONSENT : grants
 ACCOUNT ||--o{ QUOTE : requests
 QUOTE ||--o| BOOKING : converts
 BOOKING ||--|{ LEG : orders
 LEG ||--|{ ENTITLEMENT : covers
 ENTITLEMENT ||--o{ ALLOCATION : occupies
 ENTITLEMENT ||--o| QUEUE_ENTRY : awaits
 SEAT ||--o{ ALLOCATION : shares_over_time
 SERVICE ||--o{ RUN : operates
 RUN ||--|{ STOP : orders
 RUN ||--o{ SEAT : supplies
 STATION ||--o{ STOP : hosts
 STATION ||--o{ ZONE : defines
 ZONE ||--o{ ZONE_CELL : covers
 RUN o|--o{ LEG : carries
 RUN ||--o{ FARE : prices
 BOOKING ||--o{ PAYMENT : attempts
 PAYMENT ||--o{ PAYMENT_EVENT : reconciles
 PAYMENT ||--o{ REFUND : returns
 LEG ||--o| TICKET : issues
 TICKET ||--o{ PRESENTATION : rotates
 PRESENTATION o|--o{ INSPECTION : checks
 TICKET ||--o{ JOURNEY : permits
 CONSENT ||--o{ OBSERVATION : authorizes
 JOURNEY o|--o{ OBSERVATION : samples
 POLICY ||--o{ DECISION : governs
 DECISION ||--o{ REVIEW_CASE : disputes
```

## Storage contracts

- Identity uses internal numeric owner IDs, encrypted phone with keyed lookup digest and encrypted passenger snapshots. Store ciphertext envelopes with key version and nonce. OTP and refresh secrets are never stored in clear. Account roles and run duty are independent. Consent is purpose/version specific.
- Service codes identify one daily working. Stop sequence, not station code, identifies a visit. Absolute arrival/departure support overnight service. Prices are whole paise per rider and OD/class/policy. For search select the latest effective fare. Validate inter-stop ordering at import.
- GeoJSON uses WGS84 longitude then latitude. Store polygon or multipolygon plus purpose and policy. S2 tokens are canonical text. For spatial deployment enable PostGIS in a separate migration, validate geometry, backfill geometry(MultiPolygon,4326) and GiST index, then compute overlap in local metric projection. No spatial calculations in the initial catalog.
- Quote snapshot freezes legs, expiry, amounts, transfer rules and policy IDs. Leg terms include permitted route, passenger price lines, quota, product windows and cancellation terms. Flexible passes and platform tickets may omit a run. One ticket per leg with individually cancellable entitlements. The service validates family ownership, coverage, product and allocation class and totals in the transaction.
- A seat is run-specific. Set capacity 1 for exclusive inventory, 2 only for explicitly shared inventory. A given slot cannot have overlapping HELD or CONFIRMED segments. Release rows explicitly. Keep queue priority stable until exit. Future changing quota rules require versioned policy and a migration if storage changes.
- Payment events deduplicate by provider and external ID. Lock payment before refund aggregation and account before wallet changes. Service validates allocations, event transitions, eligible refund items and nonnegative balances. State checks alone cannot enforce the transition graph.
- Audit events record entity, reference, previous and next state, actor, reason and correlation ID. Grant insert and select only to runtime. Outbox payloads carry identifiers, never secrets. Keep ticket use independent of expiring evidence. Purge observations by deadline or withdrawal and pseudonymous decisions by deadline. Do not copy raw samples to analytics.
- Use additive migrations, tested backups and forward fixes. Monitor index usage before partitioning. Test conflict, adjacent reuse, cancellation release, invalid slot, duplicate callback and rollback in an isolated database before release.
