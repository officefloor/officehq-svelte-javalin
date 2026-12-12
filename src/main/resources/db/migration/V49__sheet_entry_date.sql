-- The sheet's entry date: a date, or NULL (off). While it is set it is the default date of a new
-- claim (the claim form, the quick-add bar, a pasted line with a blank date, a correction) in place
-- of the sheet's today. Not dated.
ALTER TABLE sheet ADD COLUMN entry_date DATE NULL;
