-- The sheet's cap: a person's due-total is at most this (null: no cap).
ALTER TABLE sheet ADD COLUMN cap DECIMAL(14, 2);
