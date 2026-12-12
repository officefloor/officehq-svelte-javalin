-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
-- claims added after it was saved. after_claim holds the highest claim id (across all sheets) when
-- it was saved; it applies to a claim only when the claim's id is above it. NULL: applies to every
-- claim. A claim that a forward-only version does not apply to takes the newest older version (of
-- the same grade and from-date) that does; with none, that from-date has no rate for it.
ALTER TABLE rate ADD COLUMN after_claim BIGINT;
ALTER TABLE rate_version ADD COLUMN after_claim BIGINT;
