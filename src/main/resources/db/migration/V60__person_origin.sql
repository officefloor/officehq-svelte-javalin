-- The sheet a transferred person came from (null for anyone never transferred): set by each
-- transfer to the sheet they left.
ALTER TABLE person ADD COLUMN origin_sheet VARCHAR(200);
