-- Each person's carried figure for a closed or soft-closed period, fixed when it was closed with
-- their due-total for it (the figures of their claims belonging to an earlier period that were still
-- OPEN or PENDING at the end of its last day, as PeriodController works them out). Reopening drops it
-- with the row; a person added later has none and shows 0.00.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(19, 2) NOT NULL DEFAULT 0;
