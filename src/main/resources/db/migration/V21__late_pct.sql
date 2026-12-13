-- The sheet's late percent: an overdue claim gains this percent of its figure for every full 30 days overdue.
ALTER TABLE sheet ADD COLUMN late_pct DECIMAL(7, 2) NOT NULL DEFAULT 0.00;
