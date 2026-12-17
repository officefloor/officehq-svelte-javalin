-- Pending SLA (a whole number of days; NULL is blank: none; not dated): a PENDING claim whose
-- pending day (the sheet's today when it last went to PENDING) plus the SLA is before the sheet's
-- today is pending-late.
ALTER TABLE sheet ADD COLUMN pending_sla INT;
