-- A claim's number: given when it is opened, the next one on its sheet (1, 2, ...), with no gaps
-- and never reused. A draft has none; voiding a claim clears it. The sheet keeps the last number
-- given, so a cleared number is never handed out again.
ALTER TABLE sheet ADD COLUMN last_claim_number BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE claim ADD COLUMN claim_number BIGINT;
