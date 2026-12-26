# LOCO • Software requirements specification 1.0

**Design baseline** · Passenger web and Android, examiner and operator portals · Academic simulation

This is the target contract. See [implementation status](../LOCO.md) for delivered behavior, [architecture](architecture.md) for ownership, [schema](database.md) for persistence and [experiments](algorithms.md) for research protocols. The source is LOCO Blue Book Part I, especially §§1.4, 3.1, 4.2, 5.2 and 6.2. Reserved inventory, mixed journeys and both proposed experiments extend that scope. Figures and Table 6 describe a different prototype.

## 1 • Users, scope and assumptions

Passengers plan and purchase journeys for themselves or others. Examiners inspect tickets on assigned services. Operators maintain the network, inventory and policies. Analysts see pseudonymous aggregate results. Support can review a specific disputed decision with an audit reason. One account can hold multiple roles. Guests may search only.

Target network includes Western, Central, Harbour and Trans-Harbour suburban lines and selected Mumbai connections to Pune, Nashik, Surat and Ahmedabad. Scope is a curated subset. All timetables, fares, occupancy and validation policies are synthetic until a provider supplies authorized data. Every ticket and checkout must say **Simulation • Not valid for travel**. No actual railway issuance, money movement, biometric storage, automatic fines or autonomous rebooking.

A leg is one continuous ride under one product. A segment is the interval between consecutive stops. PNR is a reservation reference. RAC is a shared or provisional reservation subject to the configured quota. A step-up is an extra check that resolves a specific uncertainty. A journey may combine products, each with its own entitlement.

P0 is required for the first end-to-end pilot. P1 completes the proposed research and product scope. All criteria below are acceptance tests, not measured outcomes.

## 2 • Functional requirements and acceptance

|ID|Priority|Required behavior and observable acceptance|
|---|---|---|
|F01|P0|Guest searches by code or station name and local travel date. Show departure, arrival including day offset, class, fare, changes, availability and data source. Equal endpoints, past departures and unavailable combinations cannot be booked. Empty results offer date or route changes.|
|F02|P0|Register or sign in with rate-limited phone OTP. Reject expired, incorrect and reused codes. Rotate refresh sessions, list and revoke devices, sign out. A revoked session fails on the next protected call.|
|F03|P0|Manage own passenger list, age band, berth preference and accessibility needs. Capture consent and allow manual station search without location. A second user cannot read or modify these records.|
|F04|P0|Reserved search works remotely. Select dated train, boarding and alighting stops, class, party, preferences and quota. Show itemized quote, hold expiry and alternatives. Two overlapping requests cannot confirm the same seat.|
|F05|P0|Unreserved single and return journeys use class, permitted route, adult and child counts and validity. Suggest source using uncertainty-aware location, let rider correct it, then apply product-specific zone policy before payment. No berth allocation. Offer station verification if location is unavailable.|
|F06|P0|Combine suburban and reserved legs in one ordered itinerary. Validate minimum interchange time and show separate prices and rules. A delayed connection displays alternatives. Never silently substitute or charge a different journey.|
|F07|P0|Issue an expiring quote in INR paise with immutable fare and policy versions. Confirm only after an authenticated sandbox payment event matches order, currency and amount. Duplicate callbacks issue no extra ticket. Late capture enters reconciliation.|
|F08|P0|Show PNR where applicable, per-passenger allocation, order history, receipt, active tickets and short-lived signed QR. Refresh without extending ticket validity. Server expiry works with the app closed. A receipt alone cannot validate travel.|
|F09|P0|Cancel eligible legs or passengers after refund preview and explicit confirmation. Release future inventory once, preserve unaffected legs and track pending, failed and completed refunds. Repeated submissions return the original result.|
|F10|P0|Assigned examiner scans online, verifies ticket status, passenger, route, time and class and records boarding or inspection. Reject a consumed presentation token. A fresh token allows another legitimate inspection. No connection means pending verification.|
|F11|P0|Operators version stations, zones, stops, schedules, quotas, coach layouts, fares, transfer times and service exceptions. Reject non-monotone stop times and changes that silently invalidate sold journeys. Log actor and reason.|
|F12|P0|Run LOCO-TRACE in observation mode first. Report allow, recheck, step-up, review or block and retain model version and reasons. Missing GPS alone cannot block a ticket. Provide an appeal path and staff resolution record.|
|F13|P0|Journey Guardian starts with explicit consent or manual check-in. Show next station, progress, interchange, destination and anomaly alerts. Stop collection on withdrawal, completion or expiry. Loss of signal leaves paid entitlement intact.|
|F14|P1|Support RAC, ordered waitlist, promotion on cancellation, berth sharing only with configured capacity, class-specific opening windows and simulated Tatkal. Display position and notify once per promotion. Waitlisted status alone confers no boarding right.|
|F15|P1|Support platform tickets, season passes, favourites, repeat travel and test wallet. Reprice repeats. Reject out-of-zone platform use and prevent negative wallet balances.|
|F16|P1|Offer opt-in notifications for delays, missed connections, refunds and destination alarms. Show stale data timestamps and deduplicate delivery.|
|F17|P1|LOCO Assist uses authorized read-only route, fare, station and ticket tools. Return provenance and an unavailable state for missing data. A prompt cannot change a booking or expose another account.|
|F18|P1|Security Lab shows model versions, evidence availability, confusion matrices, false blocks, step-ups, latency and simulation labels. Operator dashboards show aggregate demand, revenue, vacant seats and unresolved cases. Restrict raw traces.|
|F19|P1|Compare allocation strategies offline, then apply an approved version under the same inventory constraints. Record the chosen version and objective components. Examiners may report vacancies but cannot reassign without inventory authorization.|
|F20|P1|Provide English, Hindi and Marathi, screen-reader labels, keyboard operation, large text and persistent user preferences. Show status in text as well as colour.|

## 3 • Policy and error handling

- Reserved booking never requires physical presence at purchase. Apply location rules only at eligible check-in or inspection events. Unreserved policy may permit or exclude particular regions by product and time. The demo policy is configurable and does not represent official railway rules.
- Pilot defaults are a five-minute hold, five-minute OTP with five attempts, 30-second presentation token and at most one location retry before offering alternatives. Server clock governs deadlines. Timetables use Asia/Kolkata and store absolute instants.
- A passenger may decline telemetry. Offer manual search and staff verification. A new session, token or GPS observation cannot retroactively make an expired ticket valid.
- One checkout commits all mandatory legs together. If inventory expires after payment, suppress issuance, reconcile and refund. A customer may explicitly choose a partial itinerary in a new quote.
- A ticket covering multiple riders tracks each entitlement independently. Cancellation of one traveller preserves other passengers. Separate account authentication, location verification and boarding rights.
- A provider outage keeps orders pending with a reference and retry status. Never ask for another payment until the previous attempt is reconciled.

## 4 • Quality gates

|ID|Pilot acceptance target and measurement|
|---|---|
|N01|At 50 concurrent simulated users for 10 minutes after warmup, p95 search under 800 ms, verification under 300 ms and server booking under 1.5 s excluding gateway waits. Publish hardware, dataset and error rate, target below 1%.|
|N02|100 simultaneous contenders for one segment produce at most one confirmed exclusive seat. Replay 100 matching callbacks with one issue event. No orphaned allocations after worker restart.|
|N03|All protected endpoints enforce ownership and role tests. TLS outside local development, no keys in clients, no OTPs, bearer tokens, raw coordinates or payment details in logs. Test revocation and key rotation.|
|N04|Collect only purpose-specific evidence with consent. Proposed pilot raw-location TTL 24 hours, pseudonymous decision log 30 days, reviewed before any field trial. Verify deletion and consent withdrawal. Keep financial retention separately configurable.|
|N05|Test Android permissions denied, app suspended, offline and resumed. Web foreground-only behavior must be explicit. Measure battery use against fixed sampling over equal journeys.|
|N06|Test layouts at 360, 768 and 1440 px plus 200% zoom, keyboard and screen reader. Target WCAG 2.2 AA. Run participant usability testing with consent and report sample size and SUS.|
|N07|Daily encrypted backup in pilot, restore rehearsal to isolated database. Target recovery point 24 h and recovery time 4 h. Alert on pending captures, failed jobs and inventory violations.|
|N08|No research deployment gate until comparison, subgroup analysis, failure review and version rollback are documented. Separate synthetic and field results.|

## 5 • Release scenarios and traceability

|Scenario|Requirements|Expected result|
|---|---|---|
|Remote family reservation, one child cancelled|F01–04, F07–09, F14, F19|No GPS prompt, correct segment release, updated PNR and refund|
|Noisy location at Dadar, permission revoked mid-ride|F05, F12–13, N04–05|Verification alternative, tracking stops, purchased ticket remains accessible|
|Borivali–Dadar–Pune connection disrupted|F06, F16–17|Alternatives show cost and interchange time, original order unchanged|
|Two inspectors, one copied presentation|F08, F10, N02–03|Single consumption, later inspection requires fresh presentation|
|Operator changes fare during hold|F07, F11, F18|Original valid quote honored and change auditable|
|Returning commuter with season pass|F15, F20, N06|Correct validity and accessible language selection|
|Payment or database restart|F07, F09, N01–02, N07–08|Recover once, reconcile, report performance and audit trail|

Before live integration obtain provider contracts, approved fares, zone boundaries, refund and quota rules, privacy review, measured device support and field validation. These are outside the simulated pilot.
