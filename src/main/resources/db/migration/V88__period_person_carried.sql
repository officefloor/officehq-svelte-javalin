-- Each person's carried figure for a closed or soft-closed period, fixed then as their due-total for
-- it is (two decimals): the dues of their counted claims due in an earlier period and still OPEN or
-- PENDING at the end of its last day. Reopening deletes the period's rows; it is live again.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(14, 2) DEFAULT 0 NOT NULL;
