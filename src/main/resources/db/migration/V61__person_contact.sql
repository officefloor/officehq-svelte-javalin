-- A person's contact (null: none), stored trimmed and lower-cased; unique on its sheet.
ALTER TABLE person ADD COLUMN contact VARCHAR(500);
ALTER TABLE person ADD CONSTRAINT person_contact_unique UNIQUE (sheet_id, contact);
