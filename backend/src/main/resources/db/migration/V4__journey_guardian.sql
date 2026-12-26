INSERT INTO policy(kind,version,rules,valid_from)
VALUES ('TRACE','shadow-1','{"mode":"advisory","maxAccuracyMetres":500,"cellLevel":15}',now());
ALTER TABLE station ADD COLUMN demo_radius int NOT NULL DEFAULT 250 CHECK(demo_radius BETWEEN 50 AND 1000);
UPDATE station SET demo_radius=400 WHERE code IN ('DDR','CSMT','PUNE','ADI');
ALTER TABLE journey ADD COLUMN mode text NOT NULL DEFAULT 'LIVE' CHECK(mode IN ('LIVE','DEMO')),
    ADD COLUMN last_stop int NOT NULL DEFAULT 0,
    ADD COLUMN consent_id uuid REFERENCES consent,
    ADD COLUMN alert text, ADD COLUMN skip_count int NOT NULL DEFAULT 0;
CREATE UNIQUE INDEX one_open_journey ON journey(ticket_id) WHERE ended_at IS NULL;
CREATE INDEX journey_ticket ON journey(ticket_id,started_at DESC);
CREATE INDEX sample_history ON observation(journey_id,observed_at DESC);
CREATE INDEX trace_retention ON decision(delete_after);
CREATE INDEX presentation_ticket ON presentation(ticket_id,expires_at);
CREATE INDEX ticket_deadline ON ticket(valid_until);
ALTER TABLE presentation ADD COLUMN audience text NOT NULL DEFAULT 'INSPECT';
ALTER TABLE presentation ADD COLUMN revoked_at timestamptz;
CREATE OR REPLACE FUNCTION loco_end_tracking() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.state IN ('CANCELLED','COMPLETED','EXPIRED') AND NEW.state<>OLD.state THEN
    UPDATE journey SET state=NEW.state,ended_at=clock_timestamp()
    WHERE ticket_id=NEW.id AND ended_at IS NULL;
    UPDATE consent SET withdrawn_at=clock_timestamp() WHERE withdrawn_at IS NULL AND id IN
      (SELECT consent_id FROM journey WHERE ticket_id=NEW.id);
    DELETE FROM observation WHERE journey_id IN (SELECT id FROM journey WHERE ticket_id=NEW.id);
    UPDATE presentation SET revoked_at=clock_timestamp() WHERE ticket_id=NEW.id AND revoked_at IS NULL;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER stop_guardian AFTER UPDATE OF state ON ticket FOR EACH ROW EXECUTE FUNCTION loco_end_tracking();
