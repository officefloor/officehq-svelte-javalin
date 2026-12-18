-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
-- claims added after it was saved. Every claim takes a number from change_seq when it is added
-- (added_seq, by whatever path it is inserted), and a forward-only rate (and each such version and
-- history entry) the next number when it is saved (forward_seq; null for a rate that applies to every
-- claim). A claim goes by a forward-only rate only when its added_seq is greater than the rate's
-- forward_seq; otherwise it goes by the rates that applied to it, as if the rate had not been saved.
-- The rates panel, preview and calendar show the rate in force without regard to this.
-- The as-of triggers (V50, V84) are re-created around the change (see V84).
CREATE SEQUENCE change_seq START WITH 1;
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR change_seq NOT NULL;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER rate_undo;
ALTER TABLE rate ADD COLUMN forward_seq BIGINT;
CREATE TRIGGER rate_undo AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER rate_version_undo;
ALTER TABLE rate_version ADD COLUMN forward_seq BIGINT;
CREATE TRIGGER rate_version_undo AFTER INSERT, UPDATE, DELETE ON rate_version FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
ALTER TABLE rate_history ADD COLUMN forward_seq BIGINT;
-- RATE_FOR(sheet, grade, date, added_seq): the rate a claim added with added_seq goes by on the date.
CREATE ALIAS RATE_FOR FOR 'net.officefloor.hq.app.Rates.rateFor';
