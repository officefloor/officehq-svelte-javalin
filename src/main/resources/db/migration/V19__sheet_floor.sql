-- The sheet's floor (two decimals; starts at 1.00): a claim's live due is at least the floor. A
-- settled claim's frozen figure, a stated claim's bound figure and a closed period's fixed total are
-- not changed by it; settling, a statement or a close taken while a floor applies fix the floored figure.
ALTER TABLE sheet ADD COLUMN due_floor DECIMAL(14, 2) DEFAULT 1.00 NOT NULL;
