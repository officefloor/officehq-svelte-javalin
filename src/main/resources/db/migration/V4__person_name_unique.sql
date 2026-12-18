-- A person's name is unique on its sheet, compared without regard to case and ignoring the spaces
-- around it. Names are stored trimmed; name_key is the comparison form the unique index enforces.
UPDATE person SET name = TRIM(name);
ALTER TABLE person ADD COLUMN name_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(name));
CREATE UNIQUE INDEX person_sheet_name ON person (sheet_id, name_key);
