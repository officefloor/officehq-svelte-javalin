-- A correction is a claim with a negative amount; it names, by number, the SETTLED claim of the
-- same person that it corrects (null for any other claim). The amount's CHECK (amount >= 0) is
-- lifted by moving the amount to a new column: dropping the old column drops its check.
ALTER TABLE claim ADD COLUMN corrects INTEGER;
ALTER TABLE claim ADD COLUMN amount_signed DECIMAL(19, 2);
UPDATE claim SET amount_signed = amount;
ALTER TABLE claim ALTER COLUMN amount_signed SET NOT NULL;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN amount_signed RENAME TO amount;
