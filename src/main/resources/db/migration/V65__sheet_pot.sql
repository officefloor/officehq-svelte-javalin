-- The sheet's pot (two decimals, not dated); NULL when blank (none). Each member of a balanced pool
-- is shown a cut of it.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(19, 2);
