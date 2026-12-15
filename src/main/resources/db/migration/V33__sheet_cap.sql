-- The sheet's cap (two decimals; null, blank, for none): a person's due-total is at most the cap,
-- the rest of the sum of their figures showing as their excess. A due-total of n/a is not capped.
ALTER TABLE sheet ADD COLUMN cap DECIMAL(14, 2);
