-- A person's own terms in days (null: none); a claim of theirs is due by its date plus these,
-- before the terms of their grade and the sheet's.
ALTER TABLE person ADD COLUMN terms INT CHECK (terms >= 0);
