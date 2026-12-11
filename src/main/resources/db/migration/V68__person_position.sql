-- Each person's place in the sheet's list: people are listed (and taken in list order) by it,
-- lowest first. A new person goes to the end; moving a person swaps it with a neighbour's.
ALTER TABLE person ADD COLUMN list_pos BIGINT;
UPDATE person SET list_pos = id;
ALTER TABLE person ALTER COLUMN list_pos SET NOT NULL;
CREATE INDEX person_sheet_pos ON person (sheet_id, list_pos);
