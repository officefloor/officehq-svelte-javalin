-- A person's own terms: the days after a claim's date by which it is due, ahead of their grade's
-- terms and the sheet's. NULL when they have none of their own.
ALTER TABLE person ADD COLUMN terms INT;
