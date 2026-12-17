-- Review SLA (a whole number of days; NULL is blank: none; not dated): a REVIEW claim whose review
-- day (the sheet's today when it went to REVIEW) plus the SLA is before the sheet's today is late.
ALTER TABLE sheet ADD COLUMN review_sla INT;
