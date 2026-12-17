-- Claims are listed newest first by list_order, not by id: a claim moved to another person takes
-- the next list_order, so it is listed as its new person's newest claim whatever its date or id.
CREATE SEQUENCE claim_list_seq;
ALTER TABLE claim ADD COLUMN list_order BIGINT DEFAULT NEXT VALUE FOR claim_list_seq NOT NULL;
