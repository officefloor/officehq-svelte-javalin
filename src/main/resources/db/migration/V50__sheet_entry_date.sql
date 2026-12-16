-- The sheet's entry date (null: off). While set, it is the default date of a new claim in place
-- of the sheet's today: the claim form, the quick-add bar, a pasted line with a blank date and a
-- correction. Not dated.
ALTER TABLE sheet ADD COLUMN entry_date DATE;
