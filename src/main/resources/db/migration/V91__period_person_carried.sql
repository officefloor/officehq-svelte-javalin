-- Each person's carried figure for a period, fixed with their due-total when the period is closed or
-- soft-closed (removed with it when the period is reopened). Null on a row fixed before it was kept.
ALTER TABLE period_person_due ADD COLUMN carried DECIMAL(19, 2);
