-- The sheet's pending SLA: whole days, or NULL (none). Not dated. A PENDING claim whose pending day
-- (the sheet's today when it last went to PENDING, from its status log) plus the SLA is before the
-- sheet's today is pending-late.
ALTER TABLE sheet ADD COLUMN pending_sla INT NULL;
