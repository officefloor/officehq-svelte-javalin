-- A plan may name one of its sheet's descendants: its claims are then made on that sheet (null: its own sheet).
ALTER TABLE plan ADD COLUMN target_sheet_id VARCHAR(200);
