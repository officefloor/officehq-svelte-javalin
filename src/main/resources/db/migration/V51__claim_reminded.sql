-- An OPEN or PENDING claim can be reminded, once per sheet-today: reminded_on is the last day (the
-- sheet's today) a reminder was written for it; NULL when never reminded.
ALTER TABLE claim ADD COLUMN reminded_on DATE;
