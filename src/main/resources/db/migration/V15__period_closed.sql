-- A period can be closed. Closing fixes its due-total at that moment (closed_total), so later rate
-- changes do not alter it; a closed period's claims can no longer be added, edited, opened, settled
-- or voided. closed_total is null while the period is open.
ALTER TABLE period ADD COLUMN closed BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE period ADD COLUMN closed_total DECIMAL(14, 2);
