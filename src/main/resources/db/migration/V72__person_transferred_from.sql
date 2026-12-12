-- A person who arrived by a transfer: transferred_from is the id of the sheet they came from (NULL:
-- they did not arrive by a transfer).
ALTER TABLE person ADD COLUMN transferred_from VARCHAR(200);
