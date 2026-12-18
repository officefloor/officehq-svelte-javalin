-- The sheet a transferred person came from; null for anyone not brought here by a transfer.
ALTER TABLE person ADD COLUMN origin_sheet VARCHAR(255);
