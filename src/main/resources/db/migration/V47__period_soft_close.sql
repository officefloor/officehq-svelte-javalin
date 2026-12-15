-- A period can be soft-closed: its due-total (closed_total) and each person's due-total for it
-- (period_person_total) are fixed at that moment, as for a close, but claims dated inside it can
-- still be added, edited and have their status changed. A soft-closed period has soft = TRUE and
-- closed = FALSE; closing it (fixing the figures afresh) or reopening it clears soft.
ALTER TABLE period ADD COLUMN soft BOOLEAN DEFAULT FALSE NOT NULL;
-- A claim added while the period containing its date was soft-closed is a late entry.
ALTER TABLE claim ADD COLUMN late_entry BOOLEAN DEFAULT FALSE NOT NULL;
