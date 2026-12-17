-- A rate may carry a from-date: a grade may have several rates, one per from-date, and a claim uses
-- the one whose from-date is the latest on or before its date. An empty from-date applies from the
-- beginning of time. At most one rate per sheet, grade and from-date (empty included): the start
-- key stands for an empty from-date so the key can be enforced.
ALTER TABLE rate DROP PRIMARY KEY;
ALTER TABLE rate ADD COLUMN from_date DATE;
ALTER TABLE rate ADD COLUMN from_key DATE GENERATED ALWAYS AS (COALESCE(from_date, DATE '0001-01-01')) NOT NULL;
ALTER TABLE rate ADD CONSTRAINT rate_pk PRIMARY KEY (sheet_id, grade, from_key);
