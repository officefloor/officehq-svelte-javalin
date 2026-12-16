-- The sheet's floor: a claim's live due is at least it. A settled claim's frozen due, a stated
-- claim's bound figure and a closed period's fixed total are unchanged by it.
ALTER TABLE sheet ADD COLUMN floor DECIMAL(19, 2) DEFAULT 1.00 NOT NULL;
