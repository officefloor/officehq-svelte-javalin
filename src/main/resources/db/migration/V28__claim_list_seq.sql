-- A person's claims are listed newest first by list_seq: a claim takes the next value when it is
-- added, and again when it is moved to another person, so a moved claim is listed as its new
-- person's newest whatever its date or id. (The schema is built from empty, so no claim exists yet.)
CREATE SEQUENCE claim_list_seq START WITH 1;
ALTER TABLE claim ADD COLUMN list_seq BIGINT DEFAULT NEXT VALUE FOR claim_list_seq NOT NULL;
