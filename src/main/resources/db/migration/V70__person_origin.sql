-- The sheet a transferred person came from (set by their latest transfer); empty for anyone else.
ALTER TABLE person ADD COLUMN origin_sheet VARCHAR(255);
