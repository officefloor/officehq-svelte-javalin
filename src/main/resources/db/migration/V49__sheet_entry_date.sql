-- The sheet's entry date: while set, the default date of a new claim (else the sheet's today).
ALTER TABLE sheet ADD COLUMN entry_date DATE;
