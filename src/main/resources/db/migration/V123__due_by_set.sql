-- A claim's due-by set directly by a steward (CLAIM_DUE_BY_SET): it stays as set, so adding a
-- holiday later does not re-fix it.
-- The undo trigger is re-created around the change: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN due_by_set BOOLEAN DEFAULT FALSE NOT NULL;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
