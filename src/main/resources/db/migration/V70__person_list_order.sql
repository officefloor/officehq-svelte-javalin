-- A person's place in the sheet's list: people are listed by it, lowest first. A new person takes
-- the next value, so goes to the end; moving a person up or down swaps it with their neighbour's.
CREATE SEQUENCE person_list_order_seq;
ALTER TABLE person ADD COLUMN list_order BIGINT DEFAULT NEXT VALUE FOR person_list_order_seq NOT NULL;
