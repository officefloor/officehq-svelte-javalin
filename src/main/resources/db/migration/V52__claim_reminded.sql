-- The last sheet-today a reminder was written for a claim; empty when never reminded.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN reminded_on DATE;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
