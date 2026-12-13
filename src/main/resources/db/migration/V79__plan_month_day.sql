-- A plan may instead run monthly on a day of the month (1 to 31): exactly one of every_days and
-- month_day is set. A monthly plan's dates are that day in every month from the start's month (a
-- day beyond the month's length falls on its last day), dates before the start left out.
ALTER TABLE plan ALTER COLUMN every_days SET NULL;
ALTER TABLE plan ADD COLUMN month_day INT;
