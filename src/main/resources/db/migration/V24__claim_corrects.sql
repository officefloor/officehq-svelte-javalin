-- A correction is a claim with a negative amount. It names the number of the SETTLED claim of
-- the same person that it corrects; NULL for an ordinary claim. The amount's old check (>= 0, an
-- unnamed constraint) gives way to one that allows a negative amount only on a correction.
ALTER TABLE claim ADD COLUMN corrects BIGINT;
ALTER TABLE claim ADD COLUMN signed_amount DECIMAL(14, 2);
UPDATE claim SET signed_amount = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN signed_amount RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
ALTER TABLE claim ADD CONSTRAINT claim_negative_corrects CHECK (amount >= 0 OR corrects IS NOT NULL);
