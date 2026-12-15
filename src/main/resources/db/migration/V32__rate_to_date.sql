-- A rate can carry a to-date: it applies through that date (inclusive). Null means it runs on with no end.
-- A claim dated after the to-date of the rate that would apply to it (the latest from-date on or before
-- the claim's date) has no rate: its due is n/a.
ALTER TABLE rate ADD COLUMN to_date DATE;
ALTER TABLE rate ADD CONSTRAINT rate_to_after_from CHECK (to_date IS NULL OR from_date IS NULL OR to_date >= from_date);
