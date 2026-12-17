-- The sheet's entry date: a date (blank, NULL, means off), not dated. While it is set, it is the
-- default date of a new claim (the claim form, the quick-add bar, a pasted line, a correction)
-- in place of the sheet's today.
ALTER TABLE sheet ADD COLUMN entry_date DATE;
