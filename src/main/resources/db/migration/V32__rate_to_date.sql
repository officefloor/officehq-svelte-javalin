-- A rate can carry a to-date: it applies through that date (NULL: with no end). A claim dated after
-- the to-date of the rate that would apply to it (the latest from-date on or before its date) has
-- no rate, and so a due of n/a.
ALTER TABLE rate ADD COLUMN to_date DATE;
