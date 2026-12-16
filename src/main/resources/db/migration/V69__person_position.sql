-- A person's place in the sheet's list: the list, rollups and list-order actions go by it, lowest first.
ALTER TABLE person ADD COLUMN position BIGINT;
UPDATE person SET position = id;
ALTER TABLE person ALTER COLUMN position SET NOT NULL;
