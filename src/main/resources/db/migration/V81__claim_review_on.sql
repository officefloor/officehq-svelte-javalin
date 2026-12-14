-- The sheet's today when the claim went to REVIEW (its review day); null when it never did.
-- A REVIEW claim whose review day plus the sheet's review-sla days is before the sheet's today is late.
ALTER TABLE claim ADD COLUMN review_on DATE;
