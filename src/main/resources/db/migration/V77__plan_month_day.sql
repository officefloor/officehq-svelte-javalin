-- A plan runs either every N days (every_days) or monthly on a day of the month (month_day, 1 to
-- 31: a day beyond a month's length falls on its last day); exactly one of the two is set.
ALTER TABLE plan ALTER COLUMN every_days SET NULL;
ALTER TABLE plan ADD COLUMN month_day INT;
