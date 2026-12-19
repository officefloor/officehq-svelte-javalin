-- The sheet a clone was made from: a grade with no rate in force on a date on the sheet nor on its
-- parents falls back on that sheet's rates (then its parents', then the sheet it was cloned from,
-- and so on); null for a sheet that was not cloned.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
