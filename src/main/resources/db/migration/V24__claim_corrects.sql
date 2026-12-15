-- A claim with a negative amount is a correction: it names, by number, the SETTLED claim of the
-- same person that it corrects (null for an ordinary claim). The amount may now be negative, so
-- the column is rebuilt without its "0.00 or more" check (whose name the store generated).
ALTER TABLE claim ADD COLUMN signed_amount DECIMAL(14, 2);
UPDATE claim SET signed_amount = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN signed_amount RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
ALTER TABLE claim ADD COLUMN corrects INT;
