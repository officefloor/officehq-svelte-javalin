-- The sheet's period numbering from-date: NULL (blank) means off. While it is set and the sheet's
-- today is on or after it, an opened claim is numbered within its period: <period name>-<n>,
-- counting from 1 in each period (period.last_claim_number), and a claim in no period X-<n>, in its
-- own sequence (sheet.last_x_claim_number). Claims opened otherwise keep the sheet-wide sequence.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
ALTER TABLE sheet ADD COLUMN last_x_claim_number BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE period ADD COLUMN last_claim_number BIGINT DEFAULT 0 NOT NULL;

-- A claim's number (and the number a correction names) is now text: "1", "P2-1" or "X-1".
ALTER TABLE claim DROP CONSTRAINT claim_number_unique;
ALTER TABLE claim ADD COLUMN number_text VARCHAR(230);
UPDATE claim SET number_text = CAST(number AS VARCHAR(230));
ALTER TABLE claim DROP COLUMN number;
ALTER TABLE claim ALTER COLUMN number_text RENAME TO number;
ALTER TABLE claim ADD CONSTRAINT claim_number_unique UNIQUE (sheet_id, number);

ALTER TABLE claim ADD COLUMN corrects_text VARCHAR(230);
UPDATE claim SET corrects_text = CAST(corrects AS VARCHAR(230));
ALTER TABLE claim DROP COLUMN corrects;
ALTER TABLE claim ALTER COLUMN corrects_text RENAME TO corrects;
