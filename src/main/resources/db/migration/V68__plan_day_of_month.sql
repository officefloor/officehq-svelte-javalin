-- A plan may instead run monthly on a day of the month (1 to 31): its plan dates are that day in
-- every month from the start's month (a day beyond the month's length falls on its last day), the
-- dates before the start left out. Such a plan has day_of_month and no every_days; any other plan
-- has every_days and no day_of_month.
ALTER TABLE plan ALTER COLUMN every_days SET NULL;
ALTER TABLE plan ADD COLUMN day_of_month INT;
ALTER TABLE plan ADD CONSTRAINT plan_cadence CHECK (
    (every_days IS NOT NULL AND day_of_month IS NULL)
    OR (every_days IS NULL AND day_of_month BETWEEN 1 AND 31));
