-- A person's version: 1 when added, one more on every saved edit. An edit carries the version
-- its form loaded and is refused (409) when the person has been saved since.
ALTER TABLE person ADD COLUMN version BIGINT DEFAULT 1 NOT NULL;
