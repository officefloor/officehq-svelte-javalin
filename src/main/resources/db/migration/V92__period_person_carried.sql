-- Each person's carried figure for a closed or soft-closed period, fixed when the period was closed
-- alongside their due-total for it. Reopening the period removes its rows, making both live again.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(16, 2);
