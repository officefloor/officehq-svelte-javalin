-- A plan may instead run monthly on a day of the month (1 to 31): then every_days is NULL and
-- day_of_month holds the day; otherwise day_of_month is NULL.
ALTER TABLE plan ALTER COLUMN every_days SET NULL;
ALTER TABLE plan ADD COLUMN day_of_month INT;
