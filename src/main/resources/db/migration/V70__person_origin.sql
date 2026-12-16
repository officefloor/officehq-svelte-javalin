-- The sheet a transferred person came from (null: not transferred here).
ALTER TABLE person ADD COLUMN origin_sheet VARCHAR(200);
