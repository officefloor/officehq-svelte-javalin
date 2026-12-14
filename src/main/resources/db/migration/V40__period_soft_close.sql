-- A period can be soft-closed: its due-total and each person's figure for it are fixed then (in
-- closed_total and period_person_total, as for a close), but its claims can still be changed. A
-- soft-closed period has soft_closed TRUE and closed FALSE; closing it fixes the figures afresh and
-- sets closed (soft_closed FALSE); reopening clears both.
ALTER TABLE period ADD COLUMN soft_closed BOOLEAN DEFAULT FALSE NOT NULL;
-- A claim added while its date fell inside a soft-closed period.
ALTER TABLE claim ADD COLUMN late_entry BOOLEAN DEFAULT FALSE NOT NULL;
