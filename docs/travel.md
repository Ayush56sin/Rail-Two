# LOCO travel verification

The implementation is for the local demo profile. All timestamps are server checked. No field effectiveness claims are made. See [research protocol](algorithms.md) for proposed extensions.

## S2 and TRACE

At startup Geofences builds a level-15 Google S2 inverted index from demo station caps. Dadar, Mumbai CSMT, Pune and Ahmedabad use 400 m radii. Other demo stations use 250 m. Restart after changing station data. Fixes cover the entire uncertainty disc, including neighbouring cells. Score overlap using a local circular approximation after the S2 candidate check. Great-circle centre distance ranks the nearest station. No PostGIS installation is required.

POST /api/v1/eligibility accepts station and one of a scenario (INSIDE, EDGE, OUTSIDE, POOR) or consent=true with fix containing lat, lon, accuracy in metres and ISO time. The endpoint is advisory. Search and remote reservations work without GPS. No raw fix is persisted for a one-time check.

TRACE shadow-1 uses the Research.summarize support calculation. Reliability decays with fix age and uncertainty. Fixes older than 90 seconds, more than 10 seconds ahead or out of sequence are rejected. Above 500 m accuracy evidence is unavailable. For boarding, consistency is the overlap fraction. On board, approximate route alignment has weight .65 and speed continuity .35. Missing movement evidence contributes zero. Route distance uses the closest spherical segment between scheduled stops. Direction reversals, implausible speeds and off-corridor readings raise review alerts. First or weak samples can trigger RECHECK or STEP_UP. A deviation never revokes a ticket. Thresholds are illustrative. There is no learned classifier, native attestation or multi-train probabilistic matching in this version.

## Guardian

Use the signed-in owner's /api/v1/tickets/{ticket}/journey resource. GET returns the route, active session and live-window status. POST with simulation=true starts a synthetic journey. POST with simulation=false and consent=true is restricted to the travel window. POST to /observations with the session id and either deviation for simulation or fix for live use. DELETE /{id} ends tracking. Only one session can be open per leg. Progress uses ordered station indices and sufficiently accurate station matches. An arrival stops sampling without changing the ticket expiry. Simulation advances using scheduled time gaps and never writes GPS samples.

Only the latest live reading is stored encrypted. It is erased on stop, arrival, cancellation or expiry. The retention worker removes stale readings after 15 minutes on the next 30-second sweep. Journey state includes progress and alerts. Decision rows contain scores, mode and reasons, with no location, ticket or user ID, and expire after 30 days. The browser pauses in the background. Reopening a journey requires an explicit resume. A paused session may remain open until stopped or expired.

## Ticket verification

POST /api/v1/tickets/{ticket}/presentation issues a signed single-use PNG QR with a nonce, ticket reference, deadline and PREVIEW or INSPECT audience. The signing key derives from the persistent demo secret with a separate purpose label. Rotating the root secret also affects encrypted data. Keep it private. The latest presentation replaces the previous one. A partial refund invalidates existing codes on the affected leg. Neither a QR nor a screenshot is sufficient without an online server check.

GET /api/v1/duties lists only the signed-in examiner's assigned services and classes. A database operator must grant the EXAMINER role in account_role and the corresponding examiner and run_id in duty. No automatic elevation or public role assignment is provided. Test with two different demo accounts on the same server. Select the assigned service and class and capture the displayed QR on the examiner device. A loopback-only server is suitable for same-machine tests using a QR image. Do not expose the demo on a public network.

POST /api/v1/inspections accepts token, ticketId, runId and travelClass. It checks the signature, assignment, run, class, ticket status, active window and remaining entitlements before atomically consuming the nonce. Accepted inspections are recorded. The rehearsal=true option is owner-only, accepts a preview, consumes the code and returns DEMO_ONLY without creating an inspection. It never confers travel rights.

## Verification

The normal Maven suite covers S2 overlap, speed, stale evidence and QR PNG decode. Set LOCO_TEST_DB=true with the demo database credentials and LOCO_DATA_KEY for a dedicated disposable PostgreSQL instance to run LiveJourneyTest during Maven test. It exercises the live branches using synthetic coordinates and a transaction that rolls back. Never enable it against passenger data. The launcher -BookingTest runs the HTTP integration suite, including simultaneous scans, cancellation, ownership, geofencing and the rehearsal sequence.
