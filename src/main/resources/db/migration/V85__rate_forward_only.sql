-- The order claims are added in: every claim takes the next value of claim_added_seq when it is
-- added (by any path); a clone or snapshot of a claim keeps its value.
CREATE SEQUENCE claim_added_seq;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR claim_added_seq NOT NULL;
-- A rate (or an older version of one) saved with a from-date on or after the sheet's today is
-- forward-only: forward_after is a value of claim_added_seq taken when it was saved, and it applies
-- only to claims whose added_seq is greater (added after it was saved). NULL: it applies to every
-- claim.
ALTER TABLE rate ADD COLUMN forward_after BIGINT;
ALTER TABLE rate_version ADD COLUMN forward_after BIGINT;
