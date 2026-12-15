-- A person's own terms: the number of days after a claim's date it is due by, ahead of their grade's
-- and the sheet's terms. Null means none.
ALTER TABLE person ADD COLUMN terms INT;
