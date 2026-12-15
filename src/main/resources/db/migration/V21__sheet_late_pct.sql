-- The sheet's late percent (two decimals; starts at 0.00). An overdue claim's due gains the late
-- percent of its figure (bound or floored live) for every full 30 days it is overdue. The charge is
-- never bound by a statement; settling freezes it into the settled due.
ALTER TABLE sheet ADD COLUMN late_pct DECIMAL(14, 2) DEFAULT 0.00 NOT NULL;
