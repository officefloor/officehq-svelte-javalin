-- The sheet's pot: an amount with two decimals (blank, NULL, means none), not dated. Each member of
-- a balanced pool is shown a cut of it.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(14, 2);
