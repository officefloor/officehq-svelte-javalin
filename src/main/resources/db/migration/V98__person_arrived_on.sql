-- The sheet's today on which a person arrived on it by a transfer; null for anyone else.
ALTER TABLE person ADD COLUMN arrived_on DATE;
-- Re-create the person history trigger so it reads the table as it now is (see V69).
DROP TRIGGER person_history;
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
