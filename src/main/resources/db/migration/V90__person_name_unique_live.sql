-- A person transferred to another sheet no longer holds their name on this sheet: the name may be
-- given to someone new. live_name_key is name_key while the person has not been transferred away,
-- NULL after; names stay unique among those (merged people keep theirs, as a merge can be undone).
DROP INDEX person_sheet_name;
ALTER TABLE person ADD COLUMN live_name_key VARCHAR(500)
    GENERATED ALWAYS AS (CASE WHEN transferred_to IS NULL THEN LOWER(TRIM(name)) END);
CREATE UNIQUE INDEX person_sheet_name ON person (sheet_id, live_name_key);
CREATE INDEX person_sheet_name_key ON person (sheet_id, name_key);
