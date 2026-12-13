-- A plan may name one of its sheet's descendants (target_sheet; null: the plan's own sheet). Its
-- claims are then made for the person of the same name on that sheet, by that sheet's rules.
ALTER TABLE plan ADD COLUMN target_sheet VARCHAR(200);
