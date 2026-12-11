-- A rate can carry a from-date: a grade may have several rates, each in force from its from-date
-- (NULL: from the beginning of time) until the next one. A grade and from-date have one rate;
-- setting it again replaces it. from_key names the from-date, 'start' for none, so it can be keyed.
ALTER TABLE rate DROP PRIMARY KEY;
ALTER TABLE rate ADD COLUMN from_date DATE;
ALTER TABLE rate ADD COLUMN from_key VARCHAR(10)
    GENERATED ALWAYS AS (COALESCE(CAST(from_date AS VARCHAR(10)), 'start'));
ALTER TABLE rate ADD CONSTRAINT rate_grade_from UNIQUE (sheet_id, grade, from_key);
