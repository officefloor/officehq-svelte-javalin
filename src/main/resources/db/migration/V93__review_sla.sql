-- The sheet's review SLA in days (not dated; review-sla; blank: none). A REVIEW claim whose review day
-- (the sheet's today on which it went to REVIEW, from its status log) plus the SLA is before the
-- sheet's today is review-late.
ALTER TABLE sheet ADD COLUMN review_sla INT;
