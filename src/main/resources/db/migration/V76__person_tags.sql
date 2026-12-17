-- A person's tags: trimmed, lower-cased, without repeats, sorted and comma separated ("a,b"); null when
-- they have none. Each is kept on the sheet's list of every tag ever used (sheet_tag).
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN tags VARCHAR(2000);
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
