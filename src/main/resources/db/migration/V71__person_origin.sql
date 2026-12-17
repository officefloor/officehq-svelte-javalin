-- The sheet a transferred person came from; null for anyone not brought here by a transfer.
-- The as-of trigger (V50) is re-created around the change, as in V70.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN origin_sheet VARCHAR(200);
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
