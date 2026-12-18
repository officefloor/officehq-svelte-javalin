-- The sheet's pending SLA: a whole number of days (blank, NULL, means none), not dated. A PENDING
-- claim whose pending day (pending_on: the sheet's today when it last went to PENDING) plus the SLA
-- is before the sheet's today is pending-late.
-- The undo triggers are re-created around the changes: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN pending_sla INT;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN pending_on DATE;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
