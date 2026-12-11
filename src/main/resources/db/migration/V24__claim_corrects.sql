-- A claim with a negative amount is a correction: it names, by number, the SETTLED claim of the
-- same person it corrects. NULL for any other claim.
ALTER TABLE claim ADD COLUMN corrects BIGINT;

-- An amount may now be negative (a correction): rebuild the column without its CHECK (amount >= 0),
-- whose name H2 generated.
ALTER TABLE claim ADD COLUMN amount_signed DECIMAL(14, 2);
UPDATE claim SET amount_signed = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN amount_signed RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
