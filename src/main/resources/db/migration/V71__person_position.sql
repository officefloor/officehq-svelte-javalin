-- A person's place in the sheet's list: people are listed by it, lowest first. A new person goes
-- after everyone on the sheet; moving a person up or down swaps their place with their neighbour's.
-- Places may have gaps (a merge removes a person); the position shown counts from 1 in this order.
ALTER TABLE person ADD COLUMN list_pos BIGINT;
UPDATE person SET list_pos = id;
ALTER TABLE person ALTER COLUMN list_pos SET NOT NULL;
CREATE INDEX person_sheet_pos ON person (sheet_id, list_pos);
