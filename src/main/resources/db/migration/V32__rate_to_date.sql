-- A rate can carry a to-date: it applies through that date. A NULL to_date applies without end.
-- A claim dated after the to-date of the rate that would apply to it (the one whose from-date is
-- the latest on or before the claim's date) has no rate: its due is n/a.
ALTER TABLE rate ADD COLUMN to_date DATE;
