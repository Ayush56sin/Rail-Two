INSERT INTO policy(kind,version,rules,valid_from)
VALUES ('BOOKING_RISK','2','{"selection":"max validation F1","maxValidationFalseAlarm":0.05,"mode":"advisory","training":"synthetic"}',now());
