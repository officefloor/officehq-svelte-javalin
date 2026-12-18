-- A plan may name one of its sheet's descendants: its claims are then generated on that sheet, for
-- the person there of the plan's person's name. Null generates on the plan's own sheet.
ALTER TABLE plan ADD COLUMN target_sheet VARCHAR(200);
