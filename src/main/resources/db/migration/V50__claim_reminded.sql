-- An OPEN or PENDING claim can be reminded, once per sheet's today: reminded_on is the sheet's today
-- the last reminder was written on. NULL: never reminded.
ALTER TABLE claim ADD COLUMN reminded_on DATE;
