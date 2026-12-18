-- A sheet's grace days: when the sheet's today is changed, every open period whose to-date plus the
-- grace days is before the new today is closed. None (null) means off. Not dated.
ALTER TABLE sheet ADD COLUMN grace_days INT;
