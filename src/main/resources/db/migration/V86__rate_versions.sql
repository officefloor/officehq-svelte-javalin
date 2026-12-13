-- A rate is kept as versions: setting a rate for a grade and from-date that already exist keeps
-- the value it replaces as an older version and adds a new one. The rate row holds the newest
-- version (the one in force) and its number (1 for the first); each replaced version is kept in
-- rate_version.
ALTER TABLE rate ADD COLUMN version INT NOT NULL DEFAULT 1;

CREATE TABLE rate_version (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    rate_id   BIGINT        NOT NULL REFERENCES rate (id) ON DELETE CASCADE,
    version   INT           NOT NULL,
    pct       DECIMAL(6, 2) NOT NULL,
    to_date   DATE,
    UNIQUE (rate_id, version)
);
