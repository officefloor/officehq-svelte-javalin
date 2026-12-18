-- Closing (or soft-closing) a period fixes every pool member's cut for it as it stood at that moment:
-- the pools as they stood then (pools, crews, pot, retired and held people, and the day), as JSON,
-- from which the screen works out the cuts. Reopening clears it, so the cuts are live again.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER period_undo;
ALTER TABLE period ADD COLUMN pools_fixed CHARACTER VARYING(1000000);
CREATE TRIGGER period_undo AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
