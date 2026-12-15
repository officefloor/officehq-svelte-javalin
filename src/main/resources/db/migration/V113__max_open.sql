-- The sheet's maximum of OPEN and PENDING claims per person (null: none; undated): opening a claim of a person
-- who already has that many is refused.
ALTER TABLE sheet ADD COLUMN max_open INT;
