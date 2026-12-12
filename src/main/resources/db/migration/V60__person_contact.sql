-- A person's contact: trimmed and lower-cased, unique on the sheet. NULL: the person has no contact.
ALTER TABLE person ADD COLUMN contact VARCHAR(255);
CREATE UNIQUE INDEX person_contact_unique ON person (sheet_id, contact);
