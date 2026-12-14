-- When a claim is opened it receives the sheet's next claim number (1, 2, ...): no gaps, never
-- reused. sheet.last_claim_number is the last number handed out. A draft has no number; voiding a
-- claim clears its number (which is not handed out again).
ALTER TABLE sheet ADD COLUMN last_claim_number INT DEFAULT 0 NOT NULL;
ALTER TABLE claim ADD COLUMN claim_number INT;
CREATE UNIQUE INDEX claim_sheet_number ON claim (sheet_id, claim_number);
