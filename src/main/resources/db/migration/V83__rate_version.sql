-- A rate is kept as versions: setting a rate for a grade and from-date that already have one keeps
-- the value it replaces as an older version and makes the new value the next one. The rate row holds
-- the newest version (the rate in force) and its number, which is also how many versions it has.
ALTER TABLE rate ADD COLUMN version INT NOT NULL DEFAULT 1;
-- The older versions of each rate, one row per version replaced, numbered from 1.
CREATE TABLE rate_version (
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     CHAR(1)       NOT NULL,
    from_key  VARCHAR(10)   NOT NULL,
    version   INT           NOT NULL,
    pct       DECIMAL(9, 2) NOT NULL,
    from_date DATE,
    to_date   DATE,
    PRIMARY KEY (sheet_id, grade, from_key, version)
);
-- The rate table's columns changed: re-create its history trigger so it reads the table as it now is.
DROP TRIGGER rate_history;
CREATE TRIGGER rate_history AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
