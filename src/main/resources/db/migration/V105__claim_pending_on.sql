-- The sheet's today when the claim last went to PENDING (its pending day); null when it never did.
-- A PENDING claim whose pending day plus the sheet's pending-sla days is before the sheet's today is late.
ALTER TABLE claim ADD COLUMN pending_on DATE;
