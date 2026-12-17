-- The sheet a cloned sheet was copied from; a grade with no rate on the sheet nor its parents
-- takes the rate of this sheet (and so on up its parents and source). Null for a sheet not cloned.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(255);
