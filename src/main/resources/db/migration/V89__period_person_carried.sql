-- Each person's carried figure for a period, fixed (as their period figure is) when the period is
-- closed or soft-closed; null on a row fixed before this was kept.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(19, 2);
