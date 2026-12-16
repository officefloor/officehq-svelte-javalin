-- A rate is kept as versions: setting a rate for a grade and from-date that already has one keeps
-- the replaced value as an older version in rate_version and adds a new one. The rate row holds
-- the newest version (the one in force) and its version number, which counts its versions.
ALTER TABLE rate ADD COLUMN version INT DEFAULT 1 NOT NULL;
CREATE TABLE rate_version (
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     CHAR(1)       NOT NULL,
    from_date DATE,
    version   INT           NOT NULL,
    pct       DECIMAL(9, 2) NOT NULL,
    to_date   DATE
);
CREATE INDEX rate_version_sheet_grade ON rate_version (sheet_id, grade, from_date);
