-- An OPEN or PENDING claim can be reminded once per sheet-today: the last day a reminder was
-- written for the claim. NULL when it was never reminded.
ALTER TABLE claim ADD COLUMN reminded_on DATE;
