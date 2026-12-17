-- A person's version: 1 when added, one more on every save. An edit names the version it loaded;
-- a save made against a version that is no longer current is refused (someone else saved first).
ALTER TABLE person ADD COLUMN version INT DEFAULT 1 NOT NULL;
