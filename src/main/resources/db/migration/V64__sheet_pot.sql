-- The sheet's pot: an amount with two decimals shared out over each balanced pool's members by
-- their shares; NULL (blank) means none. Not dated.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(15, 2);
