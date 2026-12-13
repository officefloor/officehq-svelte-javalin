-- The sheet a sheet names as its parent (null: none): a grade with no rate in force on a date takes
-- the parent's (then its parent's, up to three levels up). Not dated.
ALTER TABLE sheet ADD COLUMN parent_id VARCHAR(200);
