-- The sheet's parent: the id of another sheet whose rates a grade falls back on when it has no
-- rate in force on a date here (then that sheet's parent, up to three levels up); null for none.
-- Not dated.
ALTER TABLE sheet ADD COLUMN parent_id VARCHAR(200);
