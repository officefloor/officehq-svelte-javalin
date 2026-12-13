-- A person's claims are listed newest first by list_seq, descending. A new claim takes the next
-- value; a claim moved to another person takes the next value again, so it is listed as its new
-- person's newest claim, whatever its date.
CREATE SEQUENCE claim_list_seq START WITH 1;
ALTER TABLE claim ADD COLUMN list_seq BIGINT DEFAULT NEXT VALUE FOR claim_list_seq NOT NULL;
CREATE INDEX claim_list ON claim (sheet_id, list_seq);
