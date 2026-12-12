-- A claim with a negative amount is a correction: it names, by number, the SETTLED claim of the
-- same person that it corrects (corrects; NULL for any other claim). The amount may now be below
-- zero, so its 0-or-more check goes: the column is replaced by one without it (the check was
-- created unnamed with the column, and dropping the column drops it).
ALTER TABLE claim ADD COLUMN signed_amount DECIMAL(15, 2);
UPDATE claim SET signed_amount = amount;
ALTER TABLE claim ALTER COLUMN signed_amount SET NOT NULL;
ALTER TABLE claim DROP COLUMN amount;
ALTER TABLE claim ALTER COLUMN signed_amount RENAME TO amount;
ALTER TABLE claim ADD COLUMN corrects INT;
