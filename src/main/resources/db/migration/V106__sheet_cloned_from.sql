-- The sheet a sheet was cloned from (null when it was not cloned): its rates stand in, after the
-- sheet's own and its parents', for a grade with none in force.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
