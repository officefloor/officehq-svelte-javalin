-- The sheet's pending SLA: a whole number of days, NULL (blank) means none. Not dated. A PENDING
-- claim whose pending day (the sheet's today when it last went to PENDING, from its status log)
-- plus the SLA is before the sheet's today is pending-late.
ALTER TABLE sheet ADD COLUMN pending_sla INT;

-- Re-create the history trigger so it reads the table's columns as they now are (see V69).
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
