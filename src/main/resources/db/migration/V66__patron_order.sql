-- The order in which a person named their patrons: a patron's share depends on it.
CREATE SEQUENCE person_patron_seq;
ALTER TABLE person_patron ADD COLUMN seq BIGINT DEFAULT NEXT VALUE FOR person_patron_seq NOT NULL;
