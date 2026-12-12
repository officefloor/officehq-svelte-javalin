-- The sheet's floor: a claim's live due (at the rate on its date) is at least this much. A settled
-- claim's frozen due, a figure bound by a statement and a closed period's total keep what they were.
ALTER TABLE sheet ADD COLUMN floor_due DECIMAL(12, 2) DEFAULT 1.00 NOT NULL CHECK (floor_due >= 0);
