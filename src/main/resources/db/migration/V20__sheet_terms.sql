-- A sheet's terms: the number of days after a claim's date that it is due by; it starts at 14.
ALTER TABLE sheet ADD COLUMN terms INT DEFAULT 14 NOT NULL;
