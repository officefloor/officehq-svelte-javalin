-- A plan may name one of its sheet's descendants (null: none): its claims are then made for the person
-- of the same name on that sheet, by that sheet's rules and in that sheet's audit.
ALTER TABLE plan ADD COLUMN target_sheet_id VARCHAR(200);
