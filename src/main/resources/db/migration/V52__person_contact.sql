-- A person's contact: stored trimmed and lower-cased, or NULL for none. A contact is unique on its
-- sheet (several people may have none).
ALTER TABLE person ADD COLUMN contact VARCHAR(500);
CREATE UNIQUE INDEX person_sheet_contact ON person (sheet_id, contact);
