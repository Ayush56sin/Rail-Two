# LOCO architecture • 1.0

[Requirements](SRS.md) · [Data](database.md) · [Algorithms](algorithms.md)

## Boundaries

```mermaid
flowchart TB
  Web[Angular passenger PWA] --> API
  Android[Angular + Capacitor Android] --> API
  Staff[Examiner and operator Angular routes] --> API
  API[Spring Boot REST /api/v1] --> Auth[Identity and access]
  API --> Plan[Network and timetable planner]
  API --> Order[Booking coordinator]
  API --> Inspect[Presentation and inspection]
  API --> Guardian[Journey Guardian]
  API --> Assist[Read-only assistant]
  Assist --> Plan
  Assist --> Order
  Order --> Stock[Inventory and allocation]
  Order --> Pay[Payment adapter]
  Order --> Risk[TRACE and policy]
  Guardian --> Risk
  Risk --> Geo[S2, zone geometry and model inference]
  Pay <--> Sandbox[Sandbox gateway]
  Order --> DB[(PostgreSQL)]
  Stock --> DB
  Auth --> DB
  Inspect --> DB
  Plan --> DB
  Guardian --> DB
  DB --> Worker[Outbox and expiry workers]
  Worker --> Push[Notifications and status updates]
```

One deployable Spring Boot service. Organize packages by domain with controllers, application services, repositories and provider ports. Modules call typed services, never write another module's tables directly. Use JDBC for range constraints, inventory and spatial queries. Use JPA selectively for CRUD. Flyway owns schema versions. Database time determines deadlines. Redis is optional for throttling and cache only. PostgreSQL remains sufficient for a single-node demo. PostGIS is an optional migration for precise geometry, S2 cells shortlist candidates.

Angular standalone routes cover search, results, passenger list, checkout, wallet, journey, account, assistance, staff scan, operator and lab. Lazy-load privileged views. Web requests go through a same-origin proxy. Use a Capacitor adapter for Android permission lifecycle, secure storage and integrity evidence. Browser support assumes foreground location and unknown native integrity. Cache public assets and timetables with freshness labels only. Never cache authenticated responses in the service worker.

## Target HTTP contract

JSON, UTC ISO instants, service dates in IST, integer paise, opaque public references. Pagination uses an opaque cursor and limit capped at 100. Except public network search and sign-in, require authenticated sessions. Staff assignment and resource ownership checked on every request. Require Idempotency-Key on financial and booking mutations. Same key and principal with different body yields 409. Errors carry code, message, requestId and optional field errors. Use 400 malformed, 401 unauthenticated, 403 unauthorized, 404 unknown, 409 conflict, 410 expired, 422 policy failure, 429 throttled and 503 unavailable.

|Module|Methods relative to /api/v1|Inputs → outputs|
|---|---|---|
|Identity|POST /auth/otp, /auth/verify, /auth/refresh, /auth/logout · GET /devices · DELETE /devices/{id}|phone and challenge → session, expiry, device list|
|Profiles|GET, POST /passengers · PATCH, DELETE /passengers/{id} · POST /consents|passenger, purpose and version → owned record|
|Network|GET /stations · GET /trips?from=...&to=...&date=... · POST /routes|station codes, date and constraints → direct trips or ranked itineraries|
|Location|POST /stations/nearby, /eligibility|consent ID, observations, product → eligible sources, action and expiry|
|Inventory|GET /runs/{id}/availability · POST /quotes, /bookings|legs, travellers, quota, quote ID → class inventory, exact totals, hold deadline|
|Payment|POST /bookings/{id}/payments · POST /webhooks/payments|attempt or signed raw event → provider reference or durable acknowledgement|
|Tickets|GET /bookings, /bookings/{id}, /tickets/{id}/presentation · POST /cancellations/preview, /cancellations|owner, selected entitlements → history, QR or refund status|
|Inspection|POST /inspections, /vacancies|scanner, purpose, presentation → verified result, audit ID|
|Journey|POST /journeys, /journeys/{id}/observations, /journeys/{id}/end|ticket, ordered fixes → next stop and confidence|
|Help|POST /assist · GET /notifications, /wallet|bounded intent and user context → authorized results|
|Operations|GET, POST /admin/network, /admin/policies · GET /admin/metrics · POST /reviews/{id}/resolve|versioned changes, aggregates and review reason → audit ID|

Only delivered endpoints are listed in the [runbook](../LOCO.md). Push updates use authenticated subscriptions scoped to the user with polling fallback. A notification prompts a fresh state read.

## Checkout and recovery

```mermaid
sequenceDiagram
  participant C as Client
  participant B as Booking
  participant D as PostgreSQL
  participant G as Payment provider
  C->>B: Quote, passengers, eligibility, request key
  B->>D: Lock ordered runs, reserve intervals, save pending order
  D-->>B: Commit holds and outbox
  B->>G: Create payment using stable attempt ID
  G-->>B: Authenticated callback
  B->>D: Deduplicate event, lock order and inventory
  alt Amount matches and all holds valid
    B->>D: Confirm allocations, issue legs, enqueue receipt atomically
  else Captured after release or mismatch
    B->>D: Reconciliation case and refund task
  end
  C->>B: Read canonical booking status
```

1. Compute ranking outside locks. Revalidate quote ownership, fare snapshot, eligibility freshness and all requested legs inside the transaction. Lock runs in increasing ID order, then booking, then allocations in ID order for every mutation. Retry serialization/deadlock conflicts with bounded jitter and the original request key.
2. No external calls under locks. Persist payment intent before contacting provider. Verify raw callback signature, order ownership, event ID, amount and currency. Never downgrade confirmed payment on an older failure. Store event and effects together. A second successful capture on another attempt requires reconciliation.
3. Expiry workers recheck deadlines while locked. Never depend on a partial index involving current time. Release stale holds explicitly. Cancellation locks the same resources, releases only eligible passenger intervals and promotes queues atomically. Refund tasks use stable provider keys. Cap cumulative refunds at captured value under payment lock.
4. Workers claim small batches with SKIP LOCKED, leases and bounded backoff. Consumers deduplicate by event ID. Reconcile unknown payment results by provider lookup. Dead letters require operator review. Audit each transition in the same commit.

## Independent state machines

- Order DRAFT → HELD → PAYMENT_PENDING → CONFIRMED → PART_CANCELLED or CANCELLED. Early states may expire or fail. Late capture → RECONCILING → REFUNDED or reviewed resolution.
- Allocation HELD → CONFIRMED → RELEASED. Waitlist → RAC → confirmed or cancelled. Promote only eligible entries with capacity. No normal seat assigned to an unconfirmed waitlist entry.
- Ticket ISSUED → ACTIVE → IN_JOURNEY → COMPLETED. Policy may cancel or expire an eligible ticket. Fraud review is separate. One scan consumes one presentation. Multiple inspections are allowed.
- Journey NOT_STARTED → IN_JOURNEY → APPROACHING → COMPLETED. PAUSED and UNCERTAIN recover without losing entitlement. Consent withdrawal ends telemetry.
- Refund PENDING → SUCCEEDED or FAILED → retried under original key. Totals derived from successful refunds.

## Trust, operations and rollout

Server-only signing keys in a secret manager, key IDs for rotation. One-time QR presentations bind ticket, validity, nonce and audience. Verify signature, current ticket, class and scanner permission before atomic consumption. Reject wrong audience or reused nonce. No raw passenger data in QR. Browser refresh via secure HttpOnly cookie with CSRF protection, Android via platform-backed storage. Hash secrets at rest, rate-limit OTP and inspection. Enforce least-privilege database roles for migration, app and analytics.

Deploy static Angular behind TLS with /api reverse proxy, private PostgreSQL, single backend and background workers. Local profile uses synthetic fixtures only. Separate public catalog, user data and restricted telemetry. Emit request IDs, latency histograms, queue age, callback conflicts and decision distributions. Roll out model versions in shadow, then limited cohort, retain rollback switch to policy-only review. Apply additive migrations before application changes, backfill and verify before retiring fields. Test restoration and rollback on isolated copies.
