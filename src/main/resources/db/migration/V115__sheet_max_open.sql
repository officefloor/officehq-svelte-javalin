-- The most OPEN or PENDING claims a person may have when another is opened; NULL: no maximum. Not dated.
ALTER TABLE sheet ADD COLUMN max_open INT;

-- Re-create the history trigger so it reads the table's columns as they now are (see V69).
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
