-- Closing (or soft-closing) a period also fixes each person's carried figure for it: the figures of
-- their counting claims belonging to an earlier period that were still OPEN or PENDING at its end.
-- Reopening removes the rows, so the carried figures are live again.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER period_person_total_undo;
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(16, 2) DEFAULT 0 NOT NULL;
CREATE TRIGGER period_person_total_undo AFTER INSERT, UPDATE, DELETE ON period_person_total FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
