-- The sheet a clone was made from (null for a sheet that was not cloned). A grade with no rate in
-- force on a date on the sheet nor on its parents takes the rate of the sheet it was cloned from.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
