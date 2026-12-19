-- The sheet's maximum of OPEN and PENDING claims per person: a whole number; NULL for none. Not dated.
ALTER TABLE sheet ADD COLUMN max_open INT;
