-- TRUE when a steward set the claim's due-by directly: it then stays as set, and a holiday added
-- later does not work it out again.
ALTER TABLE claim ADD COLUMN due_by_set BOOLEAN DEFAULT FALSE NOT NULL;

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
