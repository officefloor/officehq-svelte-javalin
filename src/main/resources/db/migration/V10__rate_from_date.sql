-- A rate can carry a from-date: a grade may have several rates, one per from-date. A NULL
-- from_date applies from the beginning of time. A claim uses the rate whose from-date is the
-- latest on or before its date. At most one row per (sheet, grade, from_date), NULL included;
-- RateController replaces a matching row inside one transaction.
ALTER TABLE rate DROP PRIMARY KEY;
ALTER TABLE rate ADD COLUMN from_date DATE;
CREATE INDEX rate_sheet_grade ON rate (sheet_id, grade, from_date);
