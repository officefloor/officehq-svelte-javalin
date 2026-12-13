-- A claim's number: given when the claim is opened, the sheet's next one (1, 2, ...), with no gaps
-- and never reused. A draft has none; a voided claim keeps the number it had (it is not given again).
-- sheet.last_claim_number is the last number given on the sheet.
ALTER TABLE sheet ADD COLUMN last_claim_number INT NOT NULL DEFAULT 0;
ALTER TABLE claim ADD COLUMN number INT;
CREATE UNIQUE INDEX claim_sheet_number ON claim (sheet_id, number);
