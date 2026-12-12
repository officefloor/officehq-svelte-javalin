-- Corrections: a claim with a negative amount corrects a SETTLED claim of the same person, named
-- by its number in `corrects` (NULL for an ordinary claim). The amount loses its ">= 0" check; the
-- column is rebuilt because H2 gave that check a generated name.
ALTER TABLE claim ADD COLUMN signed_amount DECIMAL(14, 2);
UPDATE claim SET signed_amount = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN signed_amount RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
ALTER TABLE claim ADD COLUMN corrects BIGINT;
