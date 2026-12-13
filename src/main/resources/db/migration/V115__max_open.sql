-- The sheet's maximum of OPEN or PENDING claims per person (blank: none).
ALTER TABLE sheet ADD COLUMN max_open INT;
