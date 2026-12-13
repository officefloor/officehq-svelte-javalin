-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
-- claims added after it was saved. after_claim holds, for such a version, the highest claim id in the
-- store when it was saved: only a claim with a greater id uses it; a claim at or below it uses the
-- newest older version of the same grade and from-date that it may use, or (with none) the rate it
-- would have without that grade and from-date. NULL: the version applies to every claim.
ALTER TABLE rate ADD COLUMN after_claim BIGINT;
ALTER TABLE rate_version ADD COLUMN after_claim BIGINT;
-- A rate's older versions name their sheet, so they belong to it (and its as-of view) like the rate.
ALTER TABLE rate_version ADD COLUMN sheet_id VARCHAR(200);
UPDATE rate_version v SET sheet_id = (SELECT r.sheet_id FROM rate r WHERE r.id = v.rate_id);
