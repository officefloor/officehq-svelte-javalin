-- A person can be retired from a date: set, they count as retired at once (whatever the date) and
-- no claim dated after it can be added or edited for them. NULL while not retired.
ALTER TABLE person ADD COLUMN retired_from DATE;
