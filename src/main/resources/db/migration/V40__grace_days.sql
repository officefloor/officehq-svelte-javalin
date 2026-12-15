-- A sheet's grace days (null: off; undated). When the sheet's today is changed, every open period
-- whose to-date plus the grace days is before the new today is closed, as a close by hand would.
ALTER TABLE sheet ADD COLUMN grace_days INT;
