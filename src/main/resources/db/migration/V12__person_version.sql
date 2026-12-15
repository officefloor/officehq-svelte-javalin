-- A person's version: bumped on every save, so an editor that loaded an older version is refused.
ALTER TABLE person ADD COLUMN version INT NOT NULL DEFAULT 0;
