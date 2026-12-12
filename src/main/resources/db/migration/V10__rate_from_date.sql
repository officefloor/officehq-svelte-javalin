-- A rate can carry a from-date: a grade may have several rates, each in force from its from-date
-- (NULL: from the beginning of time) until the next one. A claim takes the rate whose from-date is
-- the latest on or before its date. One rate per sheet, grade and from-date (enforced by the server,
-- since NULL from-dates are distinct in a unique key).
ALTER TABLE rate DROP PRIMARY KEY;
ALTER TABLE rate ADD COLUMN from_date DATE;
CREATE INDEX rate_sheet_grade ON rate (sheet_id, grade, from_date);
