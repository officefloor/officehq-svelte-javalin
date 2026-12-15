-- A plan runs either every N days (every_days) or monthly on a day of the month (month_day, 1 to 31; a day
-- beyond a month's length falls on its last day). Exactly one of the two is set.
ALTER TABLE plan ALTER COLUMN every_days SET NULL;
ALTER TABLE plan ADD COLUMN month_day INT CHECK (month_day BETWEEN 1 AND 31);
ALTER TABLE plan ADD CONSTRAINT plan_one_schedule CHECK ((every_days IS NULL) <> (month_day IS NULL));
