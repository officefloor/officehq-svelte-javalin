-- A plan may instead run monthly on a day of the month (1 to 31): its plan dates are that day in
-- every month from the start's month (a day beyond the month's length falls on its last day),
-- dates before the start left out. A plan has exactly one of every_days and month_day.
ALTER TABLE claim_plan ALTER COLUMN every_days SET NULL;
ALTER TABLE claim_plan ADD COLUMN month_day INT CHECK (month_day BETWEEN 1 AND 31);
ALTER TABLE claim_plan ADD CONSTRAINT claim_plan_one_schedule
    CHECK ((every_days IS NULL) <> (month_day IS NULL));
