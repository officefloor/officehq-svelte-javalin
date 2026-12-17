-- A person's patrons are kept in the order they were named: their shares of 100.00 are split equally
-- in that order, the remainder going to the first-named patron.
CREATE SEQUENCE person_patron_seq;
ALTER TABLE person_patron ADD COLUMN named_seq BIGINT DEFAULT NEXT VALUE FOR person_patron_seq NOT NULL;
