-- A rate may carry a from-date: a grade can have several rates, one per from-date. A claim uses the
-- rate whose from-date is the latest on or before the claim's date; a NULL from-date applies from
-- the beginning of time. Setting a rate for a grade and from-date that already exist replaces it.
ALTER TABLE rate DROP PRIMARY KEY;
ALTER TABLE rate ADD COLUMN from_date DATE;
ALTER TABLE rate ADD CONSTRAINT rate_grade_from UNIQUE NULLS NOT DISTINCT (sheet_id, grade, from_date);
