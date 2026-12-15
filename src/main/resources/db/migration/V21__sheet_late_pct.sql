-- A sheet's late percent (two decimals; starts at 0.00): an OPEN claim past its due-by gains this
-- percent of its figure for every full 30 days it is overdue. The charge is never bound by a statement;
-- settling freezes it into the settled due.
ALTER TABLE sheet ADD COLUMN late_pct DECIMAL(12, 2) NOT NULL DEFAULT 0.00;
