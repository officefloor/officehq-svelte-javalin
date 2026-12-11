-- A locked period: a steward locks it (and unlocks it); a locked period cannot be reopened.
ALTER TABLE period ADD COLUMN locked BOOLEAN NOT NULL DEFAULT FALSE;
-- Re-create the period's history trigger so it reads the table as it now is (see V69).
DROP TRIGGER period_history;
CREATE TRIGGER period_history AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
