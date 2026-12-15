-- Each person's carried figure for a closed or soft-closed period, fixed with their due-total when the
-- period was closed: the due of their claims belonging to an earlier period that still counted, open,
-- at the end of this one. Reopening removes the period's rows with their due-totals.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(14, 2) NOT NULL DEFAULT 0;
