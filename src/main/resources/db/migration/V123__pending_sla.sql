-- The sheet's pending SLA: a whole number of days; a PENDING claim whose pending day plus it is before
-- the sheet's today is pending-late. NULL for none. Not dated.
ALTER TABLE sheet ADD COLUMN pending_sla INT;
-- The sheet's today on which a claim last went to PENDING; NULL when it never did.
ALTER TABLE claim ADD COLUMN pending_on DATE;
