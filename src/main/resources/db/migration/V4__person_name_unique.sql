-- A person's name is unique on its sheet, compared without regard to case and with surrounding
-- spaces removed. Names are stored trimmed; name_key is the case-folded form the constraint uses.
UPDATE person SET name = TRIM(name);
ALTER TABLE person ADD COLUMN name_key VARCHAR(500) GENERATED ALWAYS AS (LOWER(name));
ALTER TABLE person ADD CONSTRAINT person_name_unique UNIQUE (sheet_id, name_key);
