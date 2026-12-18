-- A claim's late charge waived by a steward (OPEN or PENDING claims only): a waived claim bears no
-- late charge from then on, whatever its overdue state. The claim's history records it too, so the
-- sheet read as of an earlier date charges the claim as it stood then.
-- The undo trigger is re-created around the change: altering a table would leave its trigger bound to
-- the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN waived BOOLEAN DEFAULT FALSE NOT NULL;
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
ALTER TABLE claim_history ADD COLUMN waived BOOLEAN DEFAULT FALSE NOT NULL;
