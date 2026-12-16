-- The sheet's review SLA (whole days; NULL: blank, none; not dated). A REVIEW claim whose review
-- day (the sheet's today when it went to REVIEW, its latest REVIEW status log line) plus that many
-- days is before the sheet's today is late for review.
ALTER TABLE sheet ADD COLUMN review_sla INT;
