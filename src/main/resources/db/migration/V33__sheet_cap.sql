-- The sheet's cap: a person's due-total is at most this much; the rest shows as their excess.
-- NULL: no cap.
ALTER TABLE sheet ADD COLUMN due_cap DECIMAL(15, 2);
