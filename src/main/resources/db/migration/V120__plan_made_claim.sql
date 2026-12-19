-- The claim a plan date made (null for those made before this was kept): changing the plan's amount
-- also changes the amount of the claims it made that are still DRAFT.
ALTER TABLE plan_made ADD COLUMN claim_id BIGINT;
