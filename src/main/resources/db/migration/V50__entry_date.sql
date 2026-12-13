-- The sheet's entry date (null: off). While set, a new claim given no date is dated it instead of
-- the sheet's today.
ALTER TABLE sheet ADD COLUMN entry_date DATE;
