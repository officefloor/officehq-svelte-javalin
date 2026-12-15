-- People have a position in the list: each new person takes the next value of a sequence, so goes to
-- the end; moving a person up or down swaps their position with the neighbour's.
CREATE SEQUENCE person_position_seq;
ALTER TABLE person ADD COLUMN list_position BIGINT;
UPDATE person SET list_position = id;
ALTER SEQUENCE person_position_seq RESTART WITH (SELECT COALESCE(MAX(id), 0) + 1 FROM person);
ALTER TABLE person ALTER COLUMN list_position SET DEFAULT NEXT VALUE FOR person_position_seq;
ALTER TABLE person ALTER COLUMN list_position SET NOT NULL;
CREATE INDEX person_sheet_position ON person (sheet_id, list_position);
