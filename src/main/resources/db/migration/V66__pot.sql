-- The sheet's pot (null: none), not dated: a balanced pool shares it out to its members as cuts.
ALTER TABLE sheet ADD COLUMN pot DECIMAL(14, 2);
