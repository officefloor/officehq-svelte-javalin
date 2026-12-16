-- A person's contact: stored trimmed and lower-cased, unique on the sheet; null when they have none.
ALTER TABLE person ADD COLUMN contact VARCHAR(500);
CREATE UNIQUE INDEX person_sheet_contact ON person (sheet_id, contact);
