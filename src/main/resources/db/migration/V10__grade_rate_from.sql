-- A rate can carry a from-date: a grade may have several rates, each in force from its from-date
-- (a null from-date: from the beginning of time) until the next one. There is at most one rate per
-- grade and from-date (a null from-date counts as one value).
ALTER TABLE grade_rate DROP PRIMARY KEY;
ALTER TABLE grade_rate ADD COLUMN from_date DATE;
ALTER TABLE grade_rate ADD CONSTRAINT grade_rate_unique UNIQUE NULLS NOT DISTINCT (sheet_id, grade, from_date);
