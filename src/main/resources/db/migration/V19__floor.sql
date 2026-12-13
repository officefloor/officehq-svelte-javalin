-- The sheet's floor: a claim's live due (its amount at its grade's rate) is at least this figure.
-- A settled claim's frozen due, a stated claim's bound figure and a closed period's fixed total are
-- not moved by it; settling or taking a statement while a floor applies fixes the floored figure.
-- A live due of n/a stays n/a.
ALTER TABLE sheet ADD COLUMN floor DECIMAL(14, 2) NOT NULL DEFAULT 1.00;
