-- A rate may carry a to-date: it applies through it (inclusive). A claim dated after the to-date of
-- the rate that would apply to it (the latest from-date on or before its date) has no rate (n/a).
-- Null: no end. RateController refuses a to-date before the from-date.
ALTER TABLE rate ADD COLUMN to_date DATE;
