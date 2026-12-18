-- A sheet's floor: the least a claim's live due can be (two decimals); it starts at 1.00.
ALTER TABLE sheet ADD COLUMN floor DECIMAL(12, 2) DEFAULT 1.00 NOT NULL;
