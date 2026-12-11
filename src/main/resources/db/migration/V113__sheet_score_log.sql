-- The sheet's score log switch: while on, a change of the sheet's today writes a SCORE line per
-- person (their score on the day being left) before the SNAPSHOT lines. Not dated.
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN DEFAULT FALSE NOT NULL;

-- Re-create the history trigger so it reads the table's columns as they now are (see V69).
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
