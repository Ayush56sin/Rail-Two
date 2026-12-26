CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE account (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 phone_digest text UNIQUE NOT NULL, phone_cipher bytea NOT NULL,
 locale text NOT NULL DEFAULT 'en', disabled boolean NOT NULL DEFAULT false,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE account_role (
 owner_id bigint REFERENCES account, role text CHECK(role IN ('PASSENGER','EXAMINER','OPERATOR','SUPPORT','ANALYST')),
 PRIMARY KEY(owner_id,role)
);
CREATE TABLE device (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id bigint NOT NULL REFERENCES account,
 platform text NOT NULL, registered_at timestamptz NOT NULL DEFAULT now(), revoked_at timestamptz,
 UNIQUE(id,owner_id)
);
CREATE TABLE login_session (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), device_id uuid NOT NULL REFERENCES device,
 refresh_digest text UNIQUE NOT NULL, expires_at timestamptz NOT NULL, revoked_at timestamptz
);
CREATE TABLE otp_challenge (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), phone_digest text NOT NULL, secret_digest text NOT NULL,
 attempts int NOT NULL DEFAULT 0 CHECK(attempts>=0), expires_at timestamptz NOT NULL, used_at timestamptz
);
CREATE INDEX otp_phone ON otp_challenge(phone_digest,expires_at);
CREATE TABLE passenger (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id bigint NOT NULL REFERENCES account,
 profile_cipher bytea NOT NULL, UNIQUE(id,owner_id)
);
CREATE TABLE consent (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id bigint NOT NULL REFERENCES account,
 purpose text NOT NULL, version text NOT NULL, granted_at timestamptz NOT NULL DEFAULT now(), withdrawn_at timestamptz,
 UNIQUE(id,owner_id)
);
CREATE TABLE policy (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, kind text NOT NULL, version text NOT NULL,
 rules jsonb NOT NULL, valid_from timestamptz NOT NULL, UNIQUE(kind,version)
);
CREATE TABLE station (
 code text PRIMARY KEY, name text NOT NULL, lat double precision NOT NULL CHECK(lat BETWEEN -90 AND 90),
 lon double precision NOT NULL CHECK(lon BETWEEN -180 AND 180), transfer_min int NOT NULL CHECK(transfer_min>=0)
);
CREATE TABLE zone (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, station text NOT NULL REFERENCES station,
 policy_id bigint NOT NULL REFERENCES policy, purpose text NOT NULL, boundary_geojson jsonb NOT NULL
);
CREATE TABLE zone_cell (
 zone_id bigint REFERENCES zone, s2_token text, PRIMARY KEY(zone_id,s2_token)
);
CREATE INDEX cell_lookup ON zone_cell(s2_token);
CREATE TABLE service (
 code text PRIMARY KEY, name text NOT NULL, line text NOT NULL,
 product text NOT NULL CHECK(product IN ('RESERVED','UNRESERVED'))
);
CREATE TABLE run (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, service text NOT NULL REFERENCES service,
 service_day date NOT NULL, status text NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','CANCELLED','CLOSED')),
 UNIQUE(service, service_day)
);
CREATE TABLE stop (
 run_id bigint REFERENCES run, seq int CHECK(seq>0), station text NOT NULL REFERENCES station,
 arrival timestamptz NOT NULL, departure timestamptz NOT NULL CHECK(departure>=arrival),
 PRIMARY KEY(run_id,seq)
);
CREATE INDEX departures ON stop(station,departure);
CREATE TABLE fare (
 run_id bigint NOT NULL, board int NOT NULL, alight int NOT NULL CHECK(alight>board),
 class_code text NOT NULL, policy_id bigint NOT NULL REFERENCES policy, paise bigint NOT NULL CHECK(paise>=0),
 PRIMARY KEY(run_id,board,alight,class_code,policy_id),
 FOREIGN KEY(run_id,board) REFERENCES stop, FOREIGN KEY(run_id,alight) REFERENCES stop
);
CREATE TABLE seat (
 run_id bigint REFERENCES run, coach text, label text, class_code text NOT NULL, quota text NOT NULL,
 berth text NOT NULL, accessible boolean NOT NULL DEFAULT false, capacity int NOT NULL DEFAULT 1 CHECK(capacity IN (1,2)),
 PRIMARY KEY(run_id,coach,label), UNIQUE(run_id,coach,label,capacity)
);
CREATE TABLE duty (
 examiner bigint REFERENCES account, run_id bigint REFERENCES run, PRIMARY KEY(examiner,run_id)
);
CREATE TABLE quote (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id bigint NOT NULL REFERENCES account,
 snapshot jsonb NOT NULL, paise bigint NOT NULL CHECK(paise>=0), expires_at timestamptz NOT NULL, UNIQUE(id,owner_id)
);
CREATE TABLE booking (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id bigint NOT NULL REFERENCES account,
 quote_id uuid UNIQUE NOT NULL, request_key text NOT NULL, request_hash text NOT NULL,
 state text NOT NULL CHECK(state IN ('DRAFT','HELD','PAYMENT_PENDING','CONFIRMED','PART_CANCELLED','CANCELLED','EXPIRED','FAILED','RECONCILING','REFUNDED')),
 created_at timestamptz NOT NULL DEFAULT now(), hold_until timestamptz NOT NULL,
 UNIQUE(owner_id,request_key), FOREIGN KEY(quote_id,owner_id) REFERENCES quote(id,owner_id)
);
CREATE INDEX expiry_jobs ON booking(state,hold_until);
CREATE TABLE leg (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), booking_id uuid NOT NULL REFERENCES booking,
 position int NOT NULL CHECK(position>0), product text NOT NULL CHECK(product IN ('RESERVED','UNRESERVED','PLATFORM','PASS')),
 run_id bigint REFERENCES run, board int, alight int, class_code text NOT NULL,
 terms jsonb NOT NULL, paise bigint NOT NULL CHECK(paise>=0), pnr text UNIQUE,
 UNIQUE(booking_id,position), UNIQUE(id,run_id,board,alight),
 FOREIGN KEY(run_id,board) REFERENCES stop, FOREIGN KEY(run_id,alight) REFERENCES stop,
 CHECK ((run_id IS NULL AND board IS NULL AND alight IS NULL AND product<>'RESERVED') OR
 (run_id IS NOT NULL AND board IS NOT NULL AND alight IS NOT NULL AND board<alight))
);
CREATE TABLE entitlement (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), leg_id uuid NOT NULL REFERENCES leg,
 rider_no int NOT NULL CHECK(rider_no>0), rider_cipher bytea NOT NULL,
 state text NOT NULL CHECK(state IN ('PENDING','WAITLIST','RAC','CONFIRMED','CANCELLED','USED')),
 UNIQUE(leg_id,rider_no), UNIQUE(id,leg_id)
);
CREATE TABLE allocation (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 entitlement_id uuid NOT NULL, leg_id uuid NOT NULL, run_id bigint NOT NULL,
 coach text NOT NULL, label text NOT NULL, capacity int NOT NULL DEFAULT 1,
 slot int NOT NULL DEFAULT 1 CHECK(slot BETWEEN 1 AND capacity),
 board int NOT NULL, alight int NOT NULL CHECK(board<alight),
 state text NOT NULL CHECK(state IN ('HELD','CONFIRMED','RELEASED')),
 strategy text NOT NULL, score jsonb NOT NULL DEFAULT '{}',
 FOREIGN KEY(entitlement_id,leg_id) REFERENCES entitlement(id,leg_id),
 FOREIGN KEY(leg_id,run_id,board,alight) REFERENCES leg(id,run_id,board,alight),
 FOREIGN KEY(run_id,coach,label,capacity) REFERENCES seat(run_id,coach,label,capacity),
 EXCLUDE USING gist (run_id WITH =,coach WITH =,label WITH =,slot WITH =,int4range(board,alight,'[)') WITH &&)
 WHERE (state IN ('HELD','CONFIRMED'))
);
CREATE UNIQUE INDEX one_live_seat ON allocation(entitlement_id) WHERE state<>'RELEASED';
CREATE TABLE queue_entry (
 entitlement_id uuid PRIMARY KEY REFERENCES entitlement, priority bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
 quota text NOT NULL, queued_at timestamptz NOT NULL DEFAULT now(), exited_at timestamptz
);
CREATE TABLE payment (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), booking_id uuid NOT NULL REFERENCES booking,
 provider_ref text UNIQUE NOT NULL, paise bigint NOT NULL CHECK(paise>=0), currency text NOT NULL CHECK(currency='INR'),
 state text NOT NULL CHECK(state IN ('PENDING','CAPTURED','FAILED','RECONCILING','REFUNDED'))
);
CREATE TABLE payment_event (
 provider text, event_id text, payment_id uuid NOT NULL REFERENCES payment,
 received_at timestamptz NOT NULL DEFAULT now(), payload_hash text NOT NULL, result text NOT NULL,
 PRIMARY KEY(provider,event_id)
);
CREATE TABLE refund (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), payment_id uuid NOT NULL REFERENCES payment,
 request_key text UNIQUE NOT NULL, paise bigint NOT NULL CHECK(paise>0),
 state text NOT NULL CHECK(state IN ('PENDING','SUCCEEDED','FAILED')), provider_ref text UNIQUE
);
CREATE TABLE refund_item (
 refund_id uuid REFERENCES refund, entitlement_id uuid REFERENCES entitlement,
 paise bigint NOT NULL CHECK(paise>0), PRIMARY KEY(refund_id,entitlement_id)
);
CREATE TABLE ticket (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), leg_id uuid UNIQUE NOT NULL REFERENCES leg,
 valid_from timestamptz NOT NULL, valid_until timestamptz NOT NULL CHECK(valid_until>valid_from),
 state text NOT NULL CHECK(state IN ('ISSUED','ACTIVE','IN_JOURNEY','COMPLETED','CANCELLED','EXPIRED'))
);
CREATE TABLE presentation (
 nonce_digest text PRIMARY KEY, ticket_id uuid NOT NULL REFERENCES ticket,
 key_id text NOT NULL, expires_at timestamptz NOT NULL, consumed_at timestamptz
);
CREATE TABLE inspection (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), nonce_digest text REFERENCES presentation,
 examiner bigint NOT NULL, run_id bigint NOT NULL, purpose text NOT NULL, outcome text NOT NULL,
 inspected_at timestamptz NOT NULL DEFAULT now(), FOREIGN KEY(examiner,run_id) REFERENCES duty
);
CREATE UNIQUE INDEX accepted_once ON inspection(nonce_digest) WHERE outcome='ACCEPTED';
CREATE TABLE journey (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), ticket_id uuid NOT NULL REFERENCES ticket,
 state text NOT NULL, started_at timestamptz, ended_at timestamptz, CHECK(ended_at>=started_at)
);
CREATE TABLE observation (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, consent_id uuid NOT NULL REFERENCES consent,
 journey_id uuid REFERENCES journey, observed_at timestamptz NOT NULL, fix_cipher bytea NOT NULL,
 delete_after timestamptz NOT NULL CHECK(delete_after>observed_at)
);
CREATE INDEX purge_fixes ON observation(delete_after);
CREATE TABLE decision (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), subject_digest text NOT NULL,
 policy_id bigint NOT NULL REFERENCES policy, model_version text NOT NULL, metrics jsonb NOT NULL,
 action text NOT NULL CHECK(action IN ('ALLOW','RECHECK','STEP_UP','REVIEW','BLOCK')),
 reasons text[] NOT NULL, created_at timestamptz NOT NULL DEFAULT now(), delete_after timestamptz NOT NULL
);
CREATE TABLE review_case (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), decision_id uuid NOT NULL REFERENCES decision ON DELETE CASCADE,
 reviewer bigint REFERENCES account, resolution text, resolved_at timestamptz
);
CREATE TABLE wallet_entry (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, owner_id bigint NOT NULL REFERENCES account,
 request_key text UNIQUE NOT NULL, delta_paise bigint NOT NULL CHECK(delta_paise<>0), created_at timestamptz DEFAULT now()
);
CREATE TABLE favourite (
 owner_id bigint REFERENCES account, origin text REFERENCES station, destination text REFERENCES station,
 PRIMARY KEY(owner_id,origin,destination), CHECK(origin<>destination)
);
CREATE TABLE notification (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id bigint NOT NULL REFERENCES account,
 event_key text NOT NULL, message_key text NOT NULL, read_at timestamptz, UNIQUE(owner_id,event_key)
);
CREATE TABLE audit_event (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, actor bigint REFERENCES account,
 entity text NOT NULL, ref text NOT NULL, action text NOT NULL, details jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_history ON audit_event(entity,ref,id);
CREATE TABLE outbox (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), event_key text UNIQUE NOT NULL, payload jsonb NOT NULL,
 attempts int NOT NULL DEFAULT 0, next_attempt timestamptz NOT NULL DEFAULT now(), sent_at timestamptz
);
CREATE INDEX pending_outbox ON outbox(next_attempt) WHERE sent_at IS NULL;
