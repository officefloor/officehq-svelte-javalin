-- The sheet's review SLA: a whole number of days; a REVIEW claim whose review day plus it is before
-- the sheet's today is review-late. NULL for none. Not dated.
ALTER TABLE sheet ADD COLUMN review_sla INT;
-- The sheet's today on which a claim last went to REVIEW; NULL when it never did.
ALTER TABLE claim ADD COLUMN review_on DATE;
