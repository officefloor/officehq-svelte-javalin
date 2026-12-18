-- A sheet's cap: the most a person's due-total can be (two decimals); NULL means no cap.
ALTER TABLE sheet ADD COLUMN cap DECIMAL(12, 2);
