-- The sheet's pot (two decimals; NULL: blank, none; not dated). Each member of a balanced pool is
-- shown a cut of it by their share.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(14, 2);
