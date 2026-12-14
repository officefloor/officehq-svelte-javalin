-- The sheet's maximum of open claims per person (not dated; max-open; blank: none). Opening a claim is
-- refused while its person already has that many OPEN or PENDING claims.
ALTER TABLE sheet ADD COLUMN max_open INT;
