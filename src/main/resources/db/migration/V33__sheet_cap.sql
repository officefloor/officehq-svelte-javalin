-- The sheet's cap: the most a person's due-total may be (two decimals). NULL means no cap. A person's
-- due-total above it shows the cap, and the difference as their excess; an n/a due-total is not capped.
ALTER TABLE sheet ADD COLUMN due_cap DECIMAL(14, 2);
