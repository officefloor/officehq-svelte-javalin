-- A claim's external reference; empty when it has none. Unique on its sheet regardless of case
-- (checked by the server).
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN ref VARCHAR(220);
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
