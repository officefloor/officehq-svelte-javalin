-- A plan may name one of its sheet's descendants: its claims are then generated for the person of
-- the same name on that sheet (none when there is no such person), by that sheet's rules and
-- written in that sheet's audit. Null for a plan whose claims go to its own person.
ALTER TABLE plan ADD COLUMN target_sheet_id VARCHAR(200);
