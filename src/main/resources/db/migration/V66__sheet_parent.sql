-- A sheet may name a parent sheet (not dated): a grade with no rate in force on a date on this sheet takes
-- the parent's rate for that grade and date, then the parent's parent, up to three levels up.
ALTER TABLE sheet ADD COLUMN parent_id VARCHAR(200);
