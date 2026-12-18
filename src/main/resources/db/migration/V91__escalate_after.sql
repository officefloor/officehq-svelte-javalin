-- The sheet's escalation gap: a whole number of days (blank, NULL, means off), not dated. Reminding a
-- claim whose previous reminder was at least that many days before the sheet's today escalates it,
-- once per claim ever: escalated_on is the sheet-today it was escalated, empty when never.
-- The undo triggers are re-created around the changes: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN escalate_after INT;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN escalated_on DATE;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
