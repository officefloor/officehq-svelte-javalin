-- A plan may name one of its sheet's descendants: its claims are then generated on that sheet, for
-- the person there of the same name as the plan's person (none when there is no such person), by
-- that sheet's rules. Null: the plan's own sheet.
ALTER TABLE claim_plan ADD COLUMN target_sheet VARCHAR(200);
