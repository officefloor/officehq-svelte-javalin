-- The sheet's pot (two decimals; NULL: none): it is split among each balanced pool's members.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(14, 2);
