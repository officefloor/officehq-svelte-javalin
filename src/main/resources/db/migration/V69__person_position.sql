-- A person's place in the list: people are listed by COALESCE(list_pos, id), so a new person
-- (list_pos left empty) goes to the end; moving a person swaps the two places.
ALTER TABLE person ADD COLUMN list_pos BIGINT;
