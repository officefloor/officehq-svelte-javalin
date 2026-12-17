-- The descendant sheet a plan makes its claims on, for the person of the same name there, by that
-- sheet's rules; NULL when the plan makes them on its own sheet.
ALTER TABLE plan ADD COLUMN target_sheet VARCHAR(200);
