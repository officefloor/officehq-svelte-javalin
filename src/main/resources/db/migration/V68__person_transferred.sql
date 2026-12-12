-- A person transferred to another sheet: transferred_to is the id of that sheet (NULL: not
-- transferred). As a merged person, a transferred person is kept (so what the sheet kept as of past
-- dates still holds them) but is no longer on the sheet: they are listed nowhere and count in no
-- total. Their claims went with them, as new claims of the other sheet.
ALTER TABLE person ADD COLUMN transferred_to VARCHAR(200);
