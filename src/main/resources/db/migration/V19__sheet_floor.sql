-- The sheet's floor: a claim's live due is at least this much. Settled, stated and closed figures
-- keep what they were fixed at.
ALTER TABLE sheet ADD COLUMN due_floor DECIMAL(15, 2) DEFAULT 1.00 NOT NULL;
