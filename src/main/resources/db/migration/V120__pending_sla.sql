-- The sheet's pending SLA in days (not dated; pending-sla; blank: none). A PENDING claim whose pending
-- day (the sheet's today on which it last went to PENDING) plus the SLA is before the sheet's today is
-- pending-late.
ALTER TABLE sheet ADD COLUMN pending_sla INT;
