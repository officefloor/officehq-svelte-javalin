-- A claim with a negative amount is a correction: it names, by number, a SETTLED claim of the same
-- person that it corrects. The amount may now be below zero (a correction's), so the check that it
-- is 0.00 or more is dropped, by moving the amount to a column without it.
ALTER TABLE claim ADD COLUMN signed_amount DECIMAL(14, 2);
UPDATE claim SET signed_amount = amount;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN signed_amount RENAME TO amount;
ALTER TABLE claim ALTER COLUMN amount SET NOT NULL;
-- The number of the claim a correction corrects; null for any other claim.
ALTER TABLE claim ADD COLUMN corrects BIGINT;
