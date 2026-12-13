-- A period can be soft-closed: closed with soft = TRUE. Its due-total and each person's figure for it
-- are fixed as for a close, but its claims can still be added, edited, opened, settled and voided.
-- A claim added while its period is soft-closed is a late entry.
ALTER TABLE period ADD COLUMN soft BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN late_entry BOOLEAN DEFAULT FALSE NOT NULL;
