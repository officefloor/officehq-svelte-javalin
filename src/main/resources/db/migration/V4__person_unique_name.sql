-- A person's name is unique on the sheet, compared without regard to case. Names are stored
-- trimmed, so the key is the lower-cased name.
ALTER TABLE person ADD COLUMN name_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(TRIM(name)));
CREATE UNIQUE INDEX person_sheet_name ON person (sheet_id, name_key);
