-- The sheet's cap: the most a person's due-total can be (their excess is the rest). NULL: no cap.
ALTER TABLE sheet ADD COLUMN cap DECIMAL(12, 2) CHECK (cap >= 0);
