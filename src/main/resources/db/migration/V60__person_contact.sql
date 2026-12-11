-- A person's contact: stripped and lower-cased; NULL when they have none. No two people on a sheet
-- share one.
ALTER TABLE person ADD COLUMN contact VARCHAR(320);
CREATE UNIQUE INDEX person_contact_unique ON person (sheet_id, contact);

-- Re-create the history triggers of the tables whose columns were changed since their trigger was
-- created (person here; claim and sheet by V57-V59), so each reads its table as it now is.
DROP TRIGGER person_history;
CREATE TRIGGER person_history AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
DROP TRIGGER sheet_history;
CREATE TRIGGER sheet_history AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
