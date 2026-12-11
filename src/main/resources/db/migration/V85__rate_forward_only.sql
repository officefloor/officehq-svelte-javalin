-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
-- claims added after it was saved. Every claim takes the next value of claim_added_seq when it is
-- added to a sheet (by any path; a moved claim keeps its own, a clone keeps the original's).
-- forward_after is the value claim_added_seq stood at when the rate was saved: a forward-only rate
-- applies only to claims whose added_seq is above it. NULL: the rate applies to every claim.
CREATE SEQUENCE claim_added_seq START WITH 1;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR claim_added_seq NOT NULL;
ALTER TABLE rate ADD COLUMN forward_after BIGINT;
-- The tables' columns changed: re-create their history triggers so each reads its table as it now is.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER rate_history;
CREATE TRIGGER rate_history AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
