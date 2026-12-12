-- The sheet's review SLA: whole days, or NULL (none). Not dated. A REVIEW claim whose review day (the
-- sheet's today when it went to REVIEW, from its status log) plus the SLA is before the sheet's today
-- is review-late.
ALTER TABLE sheet ADD COLUMN review_sla INT NULL;
