-- A period can be soft-closed instead of closed. Soft-closing fixes its due-total (closed_total) and
-- each person's due-total for it (period_person_total) just as a close does, but claims dated in it
-- can still be added and changed; closed stays FALSE. Closing a soft-closed period fixes the figures
-- afresh; reopening it drops them, as for a closed period.
ALTER TABLE period ADD COLUMN soft_closed BOOLEAN DEFAULT FALSE NOT NULL;
-- A claim added while the period its date falls in was soft-closed is a late entry; fixed when added.
ALTER TABLE claim ADD COLUMN late_entry BOOLEAN DEFAULT FALSE NOT NULL;
