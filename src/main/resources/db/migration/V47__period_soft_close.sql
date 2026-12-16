-- A period can be soft-closed: its due-total (closed_total) and each person's figure for it
-- (period_person_total) are fixed then, as for a close, but claims dated inside it can still be
-- added, edited and change status. A soft-closed period has closed FALSE and soft_closed TRUE; a
-- close or a reopen clears soft_closed.
ALTER TABLE period ADD COLUMN soft_closed BOOLEAN DEFAULT FALSE NOT NULL;
-- Whether the claim was added while the period its date falls in was soft-closed. Kept for good.
ALTER TABLE claim ADD COLUMN late_entry BOOLEAN DEFAULT FALSE NOT NULL;
