-- The sheet's terms: the number of days after a claim's date that it is due by. An OPEN claim is
-- overdue when its due-by is before the sheet's today.
ALTER TABLE sheet ADD COLUMN terms INT DEFAULT 14 NOT NULL;
