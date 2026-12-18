-- The sheet's maximum of open claims per person, not dated: opening a claim is refused when its
-- person already has that many OPEN or PENDING claims. Empty when none.
-- The undo trigger is re-created around the change: altering a table would leave its trigger
-- bound to the table's intermediate copy.
DROP TRIGGER sheet_undo;
ALTER TABLE sheet ADD COLUMN max_open INT;
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
