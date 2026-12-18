-- A pool membership may carry a from-date and a to-date (inclusive; either null: open on that side).
-- A member whose dates do not include the sheet's today is left out of the pool entirely: not in
-- its total share, not in its balance, no cut.
ALTER TABLE pool_member ADD COLUMN from_date DATE;
ALTER TABLE pool_member ADD COLUMN to_date DATE;
