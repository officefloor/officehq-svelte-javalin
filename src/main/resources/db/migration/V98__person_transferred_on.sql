-- The sheet's today when a transfer brought the person here; null for anyone not brought here by a
-- transfer (a clone does not carry it). A steward may undo the transfer on that same sheet-today.
-- The undo trigger is re-created around the change, as in V71.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN transferred_on DATE;
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
