-- The order claims were added in, whatever path adds them: each new claim takes the next value of
-- claim_added_seq as its added_seq. A cloned claim keeps the added_seq of the claim it copies, so it
-- keeps its place against the cloned rates (see SheetCloneController).
CREATE SEQUENCE claim_added_seq START WITH 1;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR claim_added_seq NOT NULL;

-- A rate version saved with a from-date on or after the sheet's today is forward-only: it applies
-- only to claims added after it was saved. after_added holds the highest added_seq of any claim when
-- it was saved, so it applies to a claim whose added_seq is greater. Null: it applies to every claim
-- (no from-date, or one before the sheet's today when it was saved). A claim a forward-only version
-- does not apply to uses the newest older version of the same grade and from-date that does (none:
-- as if that grade had no rate from that date). See RateController.store and StatementController.forClaim.
ALTER TABLE rate ADD COLUMN after_added BIGINT;
ALTER TABLE rate_version ADD COLUMN after_added BIGINT;
