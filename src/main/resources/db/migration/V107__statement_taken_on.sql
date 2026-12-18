-- The sheet's today when each statement was taken (statement_date is the date it is as of, which a
-- statement taken as of an earlier date sets back). A person's statements are listed in the order
-- taken: by this day, then seq. Statements kept before this: taken on their statement date.
-- The undo trigger is re-created around the change: altering a table would leave its trigger bound to
-- the table's intermediate copy.
DROP TRIGGER statement_undo;
ALTER TABLE statement ADD COLUMN taken_on DATE;
UPDATE statement SET taken_on = statement_date;
ALTER TABLE statement ALTER COLUMN taken_on SET NOT NULL;
CREATE TRIGGER statement_undo AFTER INSERT, UPDATE, DELETE ON statement FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
