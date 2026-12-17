-- Closing (or soft-closing) a period fixes each person's carried figure for it too, at that moment,
-- beside their due-total for it. Reopening deletes the rows, so both are live again.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(19, 2) NOT NULL DEFAULT 0;
