-- The sheet's parent sheet: its id, or NULL (none). Not dated. A grade with no rate in force on a
-- date on this sheet takes the parent's rate for that date, then the parent's parent's, up to three
-- levels up.
ALTER TABLE sheet ADD COLUMN parent_id VARCHAR(200) NULL;
