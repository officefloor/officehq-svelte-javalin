-- The sheet's escalation gap: a whole number of days, NULL (blank) means off. Not dated. Reminding
-- a claim whose previous reminder was at least that many days before the sheet's today escalates it,
-- once per claim ever: claim.escalated marks a claim that has been escalated.
ALTER TABLE sheet ADD COLUMN escalate_after INT;
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;

-- Re-create the history triggers so they read the tables' columns as they now are (see V69).
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
