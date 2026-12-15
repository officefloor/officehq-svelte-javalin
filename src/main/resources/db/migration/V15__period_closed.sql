-- A period can be closed. Closing fixes its due-total at that moment (closed_total, two decimals):
-- later rate changes do not alter it. No claim dated inside a closed period can be added, edited,
-- opened, settled or voided; ClaimController refuses those.
ALTER TABLE period ADD COLUMN closed BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE period ADD COLUMN closed_total DECIMAL(14, 2);
