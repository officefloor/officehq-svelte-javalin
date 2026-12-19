-- Each person's carried figure for a closed or soft-closed period, fixed with their due-total for it
-- when the period was closed: the figures then of their counting claims belonging to an earlier period
-- and still OPEN or PENDING at the end of this period's last day. Reopening drops it with the line.
ALTER TABLE period_person_total ADD COLUMN carried DECIMAL(19, 2) DEFAULT 0 NOT NULL;
