-- The sheet's entry date: NULL (blank) means off. Not dated. While set, it is the default date of a
-- new claim wherever the sheet's today was: the claim form, the quick-add bar, a pasted line with a
-- blank date and a correction.
ALTER TABLE sheet ADD COLUMN entry_date DATE;
