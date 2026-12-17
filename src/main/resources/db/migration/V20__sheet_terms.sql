-- The sheet's terms: the number of days after a claim's date by which it is due (its due-by).
ALTER TABLE sheet ADD COLUMN terms INT DEFAULT 14 NOT NULL;
