-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
-- claims added after it was saved. Each claim carries the place in which it was added (added_seq,
-- from a sequence, so a claim added later always has a higher one; a clone keeps its source's). A
-- forward-only rate holds forward_after, the highest added_seq on any claim when it was saved; it
-- applies only to claims whose added_seq is above it. NULL: the rate applies to every claim.
CREATE SEQUENCE claim_added_seq;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR claim_added_seq NOT NULL;
ALTER TABLE rate ADD COLUMN forward_after BIGINT;
ALTER TABLE rate_version ADD COLUMN forward_after BIGINT;
