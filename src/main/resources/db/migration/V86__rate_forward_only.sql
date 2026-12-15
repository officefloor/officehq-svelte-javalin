-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to claims
-- added after it was saved. forward_after holds the highest claim id in the store when it was saved (claim
-- ids only grow, so a claim added later has a greater id); a claim whose id is at or below it does not use
-- the rate, and takes the rate it would have had without it. Null: the rate applies to every claim.
-- Kept on every version of a rate and in the rate log, so older versions and as-of views price alike.
ALTER TABLE rate ADD COLUMN forward_after BIGINT;
ALTER TABLE rate_version ADD COLUMN forward_after BIGINT;
ALTER TABLE rate_log ADD COLUMN forward_after BIGINT;
