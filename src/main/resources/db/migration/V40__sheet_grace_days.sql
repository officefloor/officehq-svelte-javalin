-- The sheet's grace days: a whole number of days (blank, NULL, means off), not dated. When the
-- sheet's today is changed, every open period whose to-date plus the grace days is before the new
-- today is closed automatically.
ALTER TABLE sheet ADD COLUMN grace_days INT;
