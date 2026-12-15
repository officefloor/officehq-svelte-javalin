-- The review SLA in days (null: none; undated): a REVIEW claim whose review day (the sheet's today when it went
-- to REVIEW, from its claim log) plus these days is before the sheet's today is late for review.
ALTER TABLE sheet ADD COLUMN review_sla INT;
