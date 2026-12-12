-- The version of a person's stored values, raised by every save. An editor sends back the version it
-- loaded; a save made against an older version (someone else saved since) is refused.
ALTER TABLE person ADD COLUMN version INT NOT NULL DEFAULT 1;
