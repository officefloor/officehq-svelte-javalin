-- The entry date (null: off): while set, it is the date a new claim takes when none is given,
-- in place of the sheet's today.
ALTER TABLE sheet ADD COLUMN entry_date DATE;
