-- The sheet's default grade (A, B or C), NULL (blank) for A. Not dated. The quick-add bar gives a new
-- person this grade, and an import line with a blank grade uses it; changing it changes no one.
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);

-- Re-create the history trigger so it reads the table's columns as they now are.
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
