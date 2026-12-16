-- The sheet's grace days (a whole number of days; null, blank, for off; not dated): when the sheet's
-- today is changed, every open period whose to-date plus the grace days is before the new today is
-- closed, in order of their to-dates.
ALTER TABLE sheet ADD COLUMN grace_days INT;
