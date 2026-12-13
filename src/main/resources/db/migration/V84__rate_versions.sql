-- A rate is kept as versions: setting a rate for a grade and from-date already set keeps the value
-- it replaces as an older version. grade_rate holds the newest version (the one in force) with its
-- version number (1 for the first); grade_rate_version holds the older ones.
ALTER TABLE grade_rate ADD COLUMN version INT NOT NULL DEFAULT 1;
CREATE TABLE grade_rate_version (
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     VARCHAR(1)    NOT NULL,
    from_date DATE,
    version   INT           NOT NULL,
    rate      DECIMAL(7, 2) NOT NULL,
    to_date   DATE,
    CONSTRAINT grade_rate_version_unique UNIQUE NULLS NOT DISTINCT (sheet_id, grade, from_date, version)
);
