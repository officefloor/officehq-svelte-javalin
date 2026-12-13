-- A person's version: bumped on every save, so an editor can tell whether the person it loaded
-- has been saved by someone else since (a save carrying an older version is refused).
ALTER TABLE person ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
