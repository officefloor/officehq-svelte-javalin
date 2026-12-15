-- A sheet's pot (null: none): an amount, two decimals, not dated. A balanced pool's members each take a
-- cut of it by their share.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(19, 2);
