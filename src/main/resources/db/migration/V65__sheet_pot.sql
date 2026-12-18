-- The sheet's pot: an amount (two decimals) shared out among a balanced pool's members as cuts;
-- null for none. Not dated.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(12, 2);
