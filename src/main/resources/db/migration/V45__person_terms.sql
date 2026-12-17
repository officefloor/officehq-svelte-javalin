-- A person's own terms: a whole number of days a claim of theirs is due after its date, ahead of
-- their grade's and the sheet's terms; empty for none.
ALTER TABLE person ADD COLUMN terms INT;
