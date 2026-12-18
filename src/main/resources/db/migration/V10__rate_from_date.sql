-- A rate may carry a from-date: it applies to claims dated on or after it, until a later from-date
-- of the same grade. A rate with no from-date (null) applies from the beginning of time. A grade
-- has at most one rate per from-date (null included), kept by RateController, which replaces it.
ALTER TABLE rate DROP PRIMARY KEY;
ALTER TABLE rate ADD COLUMN from_date DATE;
CREATE INDEX rate_sheet_grade ON rate (sheet_id, grade, from_date);
