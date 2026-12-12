-- The order in which a person named their patrons: shares are split in this order, the first-named
-- patron taking the remainder.
CREATE SEQUENCE person_patron_seq;
ALTER TABLE person_patron ADD COLUMN named_seq BIGINT DEFAULT NEXT VALUE FOR person_patron_seq NOT NULL;
