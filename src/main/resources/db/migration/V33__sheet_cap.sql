-- The sheet's cap: a person's due-total is at most it (the rest shows as their excess). Null: none.
ALTER TABLE sheet ADD COLUMN cap DECIMAL(19, 2);
