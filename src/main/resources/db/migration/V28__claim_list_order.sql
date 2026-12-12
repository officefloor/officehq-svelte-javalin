-- Claims are listed newest first by list_seq: a new claim takes the next value, and a claim moved to
-- another person takes the next value again, so it lists as its new person's newest claim.
CREATE SEQUENCE claim_list_seq START WITH 1;
ALTER TABLE claim ADD COLUMN list_seq BIGINT;
UPDATE claim SET list_seq = NEXT VALUE FOR claim_list_seq ORDER BY id;
ALTER TABLE claim ALTER COLUMN list_seq SET DEFAULT NEXT VALUE FOR claim_list_seq;
ALTER TABLE claim ALTER COLUMN list_seq SET NOT NULL;
