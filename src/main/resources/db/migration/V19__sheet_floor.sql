-- The sheet's floor: the least a claim's live due may be (two decimals). A settled claim's frozen
-- figure, a figure bound by a statement and a closed period's fixed total are not floored again.
ALTER TABLE sheet ADD COLUMN due_floor DECIMAL(14, 2) DEFAULT 1.00 NOT NULL;
