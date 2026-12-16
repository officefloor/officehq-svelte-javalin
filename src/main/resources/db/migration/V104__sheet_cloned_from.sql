-- The sheet a clone was made from: null for a sheet that was not cloned. A grade with no rate in
-- force on the sheet nor on its parents falls back on this sheet's rates (and on through its own).
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
