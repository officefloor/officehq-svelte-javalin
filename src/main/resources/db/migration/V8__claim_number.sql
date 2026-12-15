-- A claim gets the sheet's next number when it is opened (1, 2, ... with no gaps, never reused).
-- A draft has none; voiding a claim clears its number, which is not given out again.
ALTER TABLE sheet ADD COLUMN last_claim_number INT NOT NULL DEFAULT 0;
ALTER TABLE claim ADD COLUMN claim_number INT;
ALTER TABLE claim ADD CONSTRAINT claim_number_unique UNIQUE (sheet_id, claim_number);
