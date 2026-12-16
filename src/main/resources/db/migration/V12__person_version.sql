-- The version of a person's stored values, bumped by each save; an edit names the version it
-- loaded and is refused when someone else has saved the person since.
ALTER TABLE person ADD COLUMN version INT DEFAULT 0 NOT NULL;
