-- A sheet may name a parent sheet (NULL: none; not dated). A grade with no rate in force on a date
-- on this sheet takes its parent's rate for that grade and date, then the parent's parent, up to
-- three levels up. A sheet is never its own ancestor.
ALTER TABLE sheet ADD COLUMN parent VARCHAR(200);
