-- The sheet's late percent: charged on an overdue claim's figure for every full 30 days it is overdue.
ALTER TABLE sheet ADD COLUMN late_pct DECIMAL(5, 2) NOT NULL DEFAULT 0.00;
