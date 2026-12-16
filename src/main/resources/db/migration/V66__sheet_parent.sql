-- The sheet's parent sheet (not dated); NULL when none. A grade with no rate in force on a date
-- takes the parent's rate for it, then the parent's parent's, up to three levels up.
ALTER TABLE sheet ADD COLUMN parent_id VARCHAR(255);
