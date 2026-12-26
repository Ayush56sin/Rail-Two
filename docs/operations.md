# Operations, assistance and risk scoring

## Operator access

The Windows launcher generates a random 32-character operator code at each launch, outside Git under the chosen local database directory. Use only on loopback. Keep that directory private and outside synced folders for non-test scenarios. Existing sessions last up to eight hours or until logout. The launcher regenerates the code but does not invalidate already issued sessions. Without the launcher set LOCO_OPERATOR_CODE to a private random value of at least 32 characters. Without it operator login is disabled. This shared demo operator is unsuitable for production accountability.

POST /api/v1/auth/operator exchanges the code for a dedicated operator session. Spring Security loads account roles for each request. A passenger cannot gain operator rights by altering a client field. Admin endpoints require OPERATOR. The shared operator has no passenger role. All mutations use the same CSRF requirements as checkout.

GET /api/v1/admin?date=YYYY-MM-DD returns all-time order counts, simulated gross less successful refunds, passenger account count, open live Guardian sessions, the selected service day in IST, rolling risk totals, up to 50 unresolved cases and 12 latest operator changes. Counts by train are passenger legs. They include unreserved passengers and are not seat occupancy percentages.

POST /api/v1/admin/runs/{id} takes OPEN or CLOSED and a reason. Only future runs can change state. Under the same run lock used for booking, the service stops accepting new holds. Already held orders can still settle. Tickets remain valid. This action does not cancel a train. POST /api/v1/admin/reviews/{id} records DISMISSED or INVESTIGATED with a reason exactly once. Review resolutions do not change travel rights, payment, model weights or labels. Reasons are retained in the audit log, so avoid personal information.

## Model card · booking-lr-2

**Use.** Advisory triage for an academic booking simulator. The model does not detect device tampering or establish that a person committed fraud. GPS consistency checks continue under TRACE. Neither layer automatically denies travel.

**Training.** FraudModel generates independent synthetic rows with latent abuse and busy-traveller states and overlapping count distributions. The configured abuse prior is 16%. Inputs are holds in 15 minutes (including the current hold), declines and cancellations of orders created in the last 24 hours, login registrations in the last 24 hours, and party size. Counts are capped and normalized. A Java implementation fits an intercept and five coefficients by 350 full-batch gradient steps, learning rate 0.8 and L2 penalty 0.002 excluding the intercept. Seeds are 42917 for 4,800 training rows, 702013 for 1,600 validation rows and 952401 for 1,200 final test rows. Training is deterministic at startup. There is no external model service or upload of user records.

**Threshold.** Search 1–99% on the validation split and maximize F1 subject to a validation false alarm rate at or below 5%. The first maximizing value wins. Evaluation uses a separate test split. Report score ranking by ROC-AUC, precision, recall, F1, false alarm rate and counts. Zero denominators produce zero. The rule comparator flags at least six holds or at least three declines. Lab contributions are coefficient times normalized feature value in log odds before the intercept. A score is not a calibrated real-world probability.

**Serving.** Only a new successful hold triggers scoring, in the same transaction. Idempotent retries do not create additional decisions. Scores, mode, version, threshold, inference time and top positive signal labels are logged without passenger identifiers, coordinates or payment data. Decisions and their reviews expire after 30 days. Because there is no direct booking or account link, review triages patterns, not identities. The lab endpoint POST /api/v1/lab/evaluate uses transient validated inputs and cannot alter the server threshold. Its metrics always refer to simulated data.

## LOCO Assist

POST /api/v1/assist accepts a question up to 240 characters. It routes supported English phrases to a fixed set of read-only lookups. The assistant does not execute text, store transcripts on the server, call an external LLM or modify bookings. It understands station codes or names, direct routes, cheapest or shortest journeys, today, tomorrow and ISO dates. The default is today in IST. Other time constraints, arbitrary language and conversational follow-ups are outside the demo. PNR and latest-order lookups include the authenticated owner's ID in their SQL predicate. An unknown or foreign PNR returns the same unavailable response.

## Verification

Run Maven tests with the disposable live test settings in [the travel guide](travel.md) and run the isolated -BookingTest script in [the launcher guide](../LOCO.md). The HTTP suite temporarily closes and reopens a synthetic service and generates review cases. Use a test database only. No automatic model promotion or recalibration on operator feedback occurs. Before any operational use, validate on independent, consented and labelled observations across time, stations and passenger groups.
