-- A person's claims are listed newest first by list_order: a claim takes the next value when it is
-- added, and again when it is moved to another person, so a moved claim is listed first under its
-- new person whatever its date.
CREATE SEQUENCE claim_list_order_seq;
ALTER TABLE claim ADD COLUMN list_order BIGINT DEFAULT NEXT VALUE FOR claim_list_order_seq NOT NULL;
