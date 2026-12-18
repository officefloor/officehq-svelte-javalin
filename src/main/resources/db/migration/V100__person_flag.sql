-- A steward's flag on a person: a reason, in force while the sheet's today is on or before its
-- until-date. While in force only a steward may open the person's claims. Null when never flagged.
-- The undo trigger is re-created around the change, as in V71.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN flag_reason VARCHAR(500);
ALTER TABLE person ADD COLUMN flag_until DATE;
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
