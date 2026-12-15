-- A person's patrons carry shares that depend on the order they were named, so the naming order is
-- kept: each patron row takes the next value of a sequence when it is stored.
CREATE SEQUENCE person_patron_seq;
ALTER TABLE person_patron ADD COLUMN named_seq BIGINT DEFAULT NEXT VALUE FOR person_patron_seq NOT NULL;
