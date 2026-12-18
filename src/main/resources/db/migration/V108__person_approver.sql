-- The person's approver: a user name who may approve or reject the person's PENDING claims as a
-- steward may (never their own opening or last edit). Null when none is set.
-- The undo trigger is re-created around the change, as in V71.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN approver VARCHAR(200);
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
