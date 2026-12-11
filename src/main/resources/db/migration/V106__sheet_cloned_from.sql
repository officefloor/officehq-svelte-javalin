-- The sheet a sheet was cloned from (NULL: not a clone; never changed). A grade with no rate in force
-- on a date on a sheet nor on its parents takes the rate of the sheet it was cloned from, and so on up
-- that sheet's parents and source.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
