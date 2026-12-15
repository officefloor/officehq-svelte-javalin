-- The pending SLA in days (null: none; undated): a PENDING claim whose pending day (the sheet's today when it
-- last went to PENDING, from its claim log) plus these days is before the sheet's today is late pending.
ALTER TABLE sheet ADD COLUMN pending_sla INT;
