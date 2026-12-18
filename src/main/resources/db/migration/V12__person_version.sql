-- The version of a person: 1 when added, one more on every saved edit. An edit names the version it
-- was loaded from, and is refused when someone else has saved the person since.
ALTER TABLE person ADD COLUMN version BIGINT NOT NULL DEFAULT 1;
