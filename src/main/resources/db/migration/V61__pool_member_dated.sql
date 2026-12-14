-- A pool membership (a person's or a pool's) may carry a from-date and a to-date, both optional and
-- inclusive; the to-date is never before the from-date. A member whose dates do not include the
-- sheet's today is left out of its pool entirely: not in the total share, not in the balance, no cut.
ALTER TABLE pool_member ADD COLUMN from_date DATE;
ALTER TABLE pool_member ADD COLUMN to_date DATE;
ALTER TABLE pool_member ADD CONSTRAINT pool_member_dates CHECK (from_date IS NULL OR to_date IS NULL OR from_date <= to_date);
ALTER TABLE pool_pool ADD COLUMN from_date DATE;
ALTER TABLE pool_pool ADD COLUMN to_date DATE;
ALTER TABLE pool_pool ADD CONSTRAINT pool_pool_dates CHECK (from_date IS NULL OR to_date IS NULL OR from_date <= to_date);
