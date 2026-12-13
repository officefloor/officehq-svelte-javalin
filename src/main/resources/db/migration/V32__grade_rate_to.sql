-- A rate can carry a to-date: it applies through that date (null: until the grade's next rate).
-- A claim dated after the to-date of the rate that would apply to it has no rate (due n/a).
ALTER TABLE grade_rate ADD COLUMN to_date DATE;
