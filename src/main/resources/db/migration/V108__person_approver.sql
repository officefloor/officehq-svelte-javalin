-- The person's approver: a user name who may approve or reject the person's PENDING claims as a
-- steward may (still not one they opened or last edited). NULL for none.
ALTER TABLE person ADD COLUMN approver VARCHAR(100);
-- Re-create the person history trigger so it reads the table as it now is (see V69).
DROP TRIGGER person_history;
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
