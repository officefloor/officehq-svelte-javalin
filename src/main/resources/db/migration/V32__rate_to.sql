-- A rate may carry a to-date: it applies through that date (inclusive). NULL means no end. A claim
-- dated after the to-date of the rate that would apply to it (the latest from-date on or before the
-- claim's date) has no rate, and its due is n/a.
ALTER TABLE rate ADD COLUMN to_date DATE;
