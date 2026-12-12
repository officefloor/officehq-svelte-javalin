-- A person's place in the sheet's list (lowest first). New people go to the end; moving a person
-- up or down swaps their place with the neighbour's.
CREATE SEQUENCE person_list_pos_seq;
ALTER TABLE person ADD COLUMN list_pos BIGINT DEFAULT NEXT VALUE FOR person_list_pos_seq NOT NULL;
CREATE INDEX person_sheet_list_pos ON person (sheet_id, list_pos);
