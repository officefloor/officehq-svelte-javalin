-- The sheet a transferred person came from, and the name they had there (null: not transferred).
ALTER TABLE person ADD COLUMN origin_sheet VARCHAR(255);
ALTER TABLE person ADD COLUMN origin_name VARCHAR(255);
