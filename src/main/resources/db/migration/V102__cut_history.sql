-- Cut history: each pool, pool membership, crew and crew membership records the sheet's today on
-- which it was added (NULL for those added before this was kept: always there), and the pot is
-- recorded in setting_dated under the key 'pot' from the sheet's today on which it was set, so a
-- member's cut can be worked out as it stood at the end of a past period.
ALTER TABLE pool ADD COLUMN added_on DATE;
ALTER TABLE pool_member ADD COLUMN added_on DATE;
ALTER TABLE crew ADD COLUMN added_on DATE;
ALTER TABLE crew_member ADD COLUMN added_on DATE;
INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)
    SELECT id, 'pot', DATE '0001-01-01', CAST(pot AS VARCHAR) FROM sheet WHERE pot IS NOT NULL;
