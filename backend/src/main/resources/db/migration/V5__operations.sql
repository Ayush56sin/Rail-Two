INSERT INTO policy(kind,version,rules,valid_from)
VALUES ('BOOKING_RISK','1','{"threshold":0.65,"mode":"advisory","training":"synthetic"}',now());

CREATE INDEX decisions_by_model ON decision(model_version,created_at DESC);
CREATE INDEX unresolved_reviews ON review_case(decision_id) WHERE resolved_at IS NULL;
CREATE INDEX service_day_runs ON run(service_day,service);
CREATE INDEX devices_by_account ON device(owner_id,registered_at);
CREATE INDEX operational_changes ON audit_event(created_at DESC) WHERE entity IN ('RUN','REVIEW');
CREATE UNIQUE INDEX one_review_per_decision ON review_case(decision_id);
