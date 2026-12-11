-- A steward's flag on a person: why, and the last day it is in force. While the sheet's today is on
-- or before flag_until only a steward may open a claim of the person; after it the flag has no effect.
ALTER TABLE person ADD COLUMN flag_reason VARCHAR(500);
ALTER TABLE person ADD COLUMN flag_until DATE;
-- Re-create the person history trigger so it reads the table as it now is (see V69).
DROP TRIGGER person_history;
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
