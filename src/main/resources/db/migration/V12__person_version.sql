-- The version of a person, raised by one on every save. An edit names the version it loaded and
-- is refused (409) when someone else has saved the person since.
ALTER TABLE person ADD COLUMN version INT NOT NULL DEFAULT 0;
