-- A person's contact: stored without surrounding spaces and lower-cased; empty (NULL) for none.
-- No two people on a sheet share a contact.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER person_undo;
ALTER TABLE person ADD COLUMN contact VARCHAR(200);
ALTER TABLE person ADD CONSTRAINT person_contact_unique UNIQUE (sheet_id, contact);
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
