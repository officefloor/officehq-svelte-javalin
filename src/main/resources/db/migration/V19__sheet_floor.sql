-- A sheet's floor: the least a claim's live due can be (two decimals). It starts at 1.00. A settled
-- claim's frozen figure, a claim's figure bound by a statement and a closed period's fixed total keep
-- what they had; a claim with no rate to work from stays n/a.
ALTER TABLE sheet ADD COLUMN due_floor DECIMAL(12, 2) NOT NULL DEFAULT 1.00;
