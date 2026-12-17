-- A plan may instead run monthly on a day of the month (1 to 31): exactly one of every_days and
-- month_day is set. A day beyond a month's length falls on its last day.
ALTER TABLE plan ALTER COLUMN every_days SET NULL;
ALTER TABLE plan ADD COLUMN month_day INT CHECK (month_day BETWEEN 1 AND 31);
ALTER TABLE plan ADD CONSTRAINT plan_every_or_day CHECK ((every_days IS NULL) <> (month_day IS NULL));
