-- The most OPEN or PENDING claims a person may have (a whole number, not dated; null: none).
-- Opening a claim is refused while its person already has that many.
ALTER TABLE sheet ADD COLUMN max_open INT;
