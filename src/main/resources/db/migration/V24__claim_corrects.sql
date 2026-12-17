-- A claim with a negative amount is a correction: it names, by number, the SETTLED claim of the
-- same person that it corrects. Null for an ordinary claim.
ALTER TABLE claim ADD COLUMN corrects INT;
-- A correction's amount is below 0.00: the amount column loses its "0.00 or more" check (it is
-- rebuilt without it; the server checks the sign).
ALTER TABLE claim ADD COLUMN amount_signed DECIMAL(14, 2);
UPDATE claim SET amount_signed = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN amount_signed RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
