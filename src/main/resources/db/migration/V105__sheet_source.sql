-- The sheet a sheet was cloned from (null when it was not cloned): when a grade has no rate in force
-- on a date on the sheet nor on its parents, the source's rate is used (and so on up its chain).
ALTER TABLE sheet ADD COLUMN source_id VARCHAR(200);
