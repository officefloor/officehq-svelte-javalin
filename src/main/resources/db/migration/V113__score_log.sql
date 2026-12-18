-- The sheet's score log switch, not dated: while on, a change of the sheet's today writes a SCORE line
-- per person (their score on the day being left) before the SNAPSHOT lines.
-- The undo trigger is re-created around the change: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
