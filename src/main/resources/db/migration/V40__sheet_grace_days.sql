-- The sheet's grace days: a whole number of days, NULL (blank) means off. Not dated. While set,
-- changing the sheet's today closes every open period whose to-date plus the grace days is before
-- the new today, in order of their to-dates.
ALTER TABLE sheet ADD COLUMN grace_days INT;
