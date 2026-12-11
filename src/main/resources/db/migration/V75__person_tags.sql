-- A person's tags: comma separated, each trimmed and lower-cased, without repeats, sorted; NULL: none.
ALTER TABLE person ADD COLUMN tags VARCHAR(1000);

-- Re-create the history trigger so it reads the person table's columns as they now are.
DROP TRIGGER person_history;
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
