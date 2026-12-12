-- The sheet's maximum of open claims per person: a whole number, or NULL (blank: none). Not dated.
-- Opening a claim is refused while its person already has that many OPEN or PENDING claims.
ALTER TABLE sheet ADD COLUMN max_open INT NULL;
