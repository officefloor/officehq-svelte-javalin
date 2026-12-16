-- A person's own terms, in days: used in place of their grade's and the sheet's when a claim's
-- due-by is fixed. NULL: the person has no terms of their own.
ALTER TABLE person ADD COLUMN terms INT;
