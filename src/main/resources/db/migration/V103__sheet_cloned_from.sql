-- The sheet a sheet was cloned from (null: not a clone): a grade with no rate in force on a date on
-- the sheet nor on its parents takes the source's rate (then up its parents and its source). Not dated.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
