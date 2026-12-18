-- The sheet's score thresholds: whole numbers (blank, NULL, means unset), not dated. While both are
-- set, each person shows a band: HIGH at or above score_high, MID at or above score_mid, else LOW.
-- The undo trigger is re-created around the change: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN score_mid INT;
ALTER TABLE sheet ADD COLUMN score_high INT;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
