-- The sheet's default grade: one of the grades (blank, NULL, means A), not dated. The quick-add bar
-- gives a new person this grade, and an import line with a blank grade takes it. Changing it changes
-- no one already on the sheet.
-- The undo trigger is re-created around the change: altering a table would leave its trigger bound
-- to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
