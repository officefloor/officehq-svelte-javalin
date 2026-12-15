-- The sheet's terms: a whole number of days (starts at 14). A claim's due-by is its date plus the
-- terms; an OPEN claim whose due-by is before the sheet's today is overdue.
ALTER TABLE sheet ADD COLUMN terms INT DEFAULT 14 NOT NULL;
