-- A claim's number: given when it is opened, the sheet's next number (1, 2, ...), with no gaps
-- and never reused. A draft has none; voiding clears it. The sheet keeps the last number given.
ALTER TABLE sheet ADD COLUMN last_claim_number INT DEFAULT 0 NOT NULL;
ALTER TABLE claim ADD COLUMN number INT;
ALTER TABLE claim ADD CONSTRAINT claim_number_unique UNIQUE (sheet_id, number);
