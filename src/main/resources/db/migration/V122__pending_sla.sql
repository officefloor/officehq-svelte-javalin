-- The sheet's pending SLA in days (blank: none).
ALTER TABLE sheet ADD COLUMN pending_sla INT;
