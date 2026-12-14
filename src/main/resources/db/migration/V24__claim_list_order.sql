-- A person's claims are listed newest first by list_order, not by id: a claim moved to another person
-- takes the next list_order, so it is listed as its new person's newest claim whatever its date.
-- A new claim takes the next value of the sequence; existing claims keep the order of their ids
-- (the sequence starts above any id).
CREATE SEQUENCE claim_list_order START WITH 1000000000;
ALTER TABLE claim ADD COLUMN list_order BIGINT DEFAULT NEXT VALUE FOR claim_list_order NOT NULL;
UPDATE claim SET list_order = id;
