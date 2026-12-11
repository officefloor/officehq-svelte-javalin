-- Claim numbers: an opened claim takes the sheet's next number (1, 2, ...), never reused. A draft
-- has none, and voiding a claim clears its number. The sheet keeps the last number it gave out.
ALTER TABLE sheet ADD COLUMN last_claim_number BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE claim ADD COLUMN number BIGINT;
ALTER TABLE claim ADD CONSTRAINT claim_number_unique UNIQUE (sheet_id, number);
