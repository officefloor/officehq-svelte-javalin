-- The last sheet-today a reminder was written for the claim (REMIND); null when it never was.
-- A claim can be reminded while OPEN or PENDING, once per sheet-today.
ALTER TABLE claim ADD COLUMN reminded_on DATE;
