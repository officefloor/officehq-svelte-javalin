-- The sheet a person was transferred from (null for anyone not transferred in).
ALTER TABLE person ADD COLUMN transferred_from VARCHAR(200);
