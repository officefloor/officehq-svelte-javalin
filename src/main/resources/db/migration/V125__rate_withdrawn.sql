-- A steward can withdraw a rate: the newest version of a grade and from-date is removed, and the
-- version before it (when there is one) is in force again; with none the rate is gone. The history
-- (V49) records a withdrawal as an entry marked withdrawn: read as of a date, it takes away the
-- newest entry before it for that grade and from-date.
ALTER TABLE rate_history ADD COLUMN withdrawn BOOLEAN DEFAULT FALSE NOT NULL;
