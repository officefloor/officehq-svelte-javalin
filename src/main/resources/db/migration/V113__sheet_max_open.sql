-- The sheet's maximum of open claims per person (a whole number; NULL: blank, none; not dated).
-- A claim is not opened while its person already has that many OPEN or PENDING claims.
ALTER TABLE sheet ADD COLUMN max_open INT;
