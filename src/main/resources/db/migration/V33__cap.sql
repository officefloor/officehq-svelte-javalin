-- The cap: a person's due-total is at most this figure (null: no cap). A due-total of n/a is not capped.
ALTER TABLE sheet ADD COLUMN cap DECIMAL(14, 2);
