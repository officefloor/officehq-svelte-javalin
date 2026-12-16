-- The sheet's parent sheet (NULL: none; not dated). A grade with no rate in force on a date on the
-- sheet uses its parent's rate for that grade and date, then the parent's parent, up to three
-- levels up.
ALTER TABLE sheet ADD COLUMN parent_id VARCHAR(200);
