-- A period can be closed: closing fixes its due-total at that moment (closed_total), which later
-- rate changes do not alter. No claim dated inside a closed period can be added, edited or have
-- its status changed.
ALTER TABLE period ADD COLUMN closed BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE period ADD COLUMN closed_total DECIMAL(16, 2);
