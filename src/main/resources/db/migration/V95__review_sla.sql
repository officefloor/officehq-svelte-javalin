-- The sheet's review SLA: a whole number of days (blank, NULL, means none), not dated. A REVIEW claim
-- whose review day (review_on: the sheet's today when it went to REVIEW) plus the SLA is before the
-- sheet's today is review-late.
-- The undo triggers are re-created around the changes: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN review_sla INT;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN review_on DATE;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
