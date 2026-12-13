-- A claim with a negative amount is a correction: it names, by number, a SETTLED claim of the same
-- person that it corrects (claim.corrects; null for an ordinary claim). An amount may now be
-- negative, so the amount column is rebuilt without its "0.00 or more" check.
ALTER TABLE claim ADD COLUMN amount_signed DECIMAL(14, 2);
UPDATE claim SET amount_signed = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN amount_signed RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
ALTER TABLE claim ADD COLUMN corrects INT;
ALTER TABLE claim ADD CONSTRAINT claim_correction CHECK ((amount < 0) = (corrects IS NOT NULL));
