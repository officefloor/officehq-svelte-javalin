-- A soft-closed period: its due-total (closed_total) and each person's figure for it
-- (period_person_total) are fixed, as for a close, but claims dated inside it may still change.
-- A soft-closed period is not closed (closed stays FALSE).
ALTER TABLE period ADD COLUMN soft BOOLEAN NOT NULL DEFAULT FALSE;
-- A claim added while the period its date lies in was soft-closed.
ALTER TABLE claim ADD COLUMN late_entry BOOLEAN NOT NULL DEFAULT FALSE;
