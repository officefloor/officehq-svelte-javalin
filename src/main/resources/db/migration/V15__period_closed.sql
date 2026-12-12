-- A period can be closed. Closing fixes its due-total at that moment (closed_total); once closed, no
-- claim dated inside it can be added, edited, opened, settled or voided.
ALTER TABLE period ADD COLUMN closed BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE period ADD COLUMN closed_total DECIMAL(16, 2);
