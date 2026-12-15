-- A person's contact: stored trimmed and lower-cased; NULL is none. No two people on a sheet share one.
ALTER TABLE person ADD COLUMN contact VARCHAR(500);
CREATE UNIQUE INDEX person_sheet_contact ON person (sheet_id, contact);
