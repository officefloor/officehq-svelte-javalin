-- The sheet's pot: two decimals, or NULL (none). Not dated. Each member of a balanced pool shows a
-- cut of it by their share.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(14, 2) NULL;
