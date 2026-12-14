-- A claim with a negative amount is a correction: it names, by number, a SETTLED claim of the same
-- person that it corrects (corrects, NULL for an ordinary claim). The amount may now be negative, so
-- the column is rebuilt without its old "0.00 or more" check (which H2 named for itself).
ALTER TABLE claim ADD COLUMN amount_signed DECIMAL(14, 2);
UPDATE claim SET amount_signed = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN amount_signed RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
ALTER TABLE claim ADD COLUMN corrects INT;
