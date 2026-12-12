-- A rate is kept as versions. The rate table holds the version in force for each sheet, grade and
-- from-date, with its version number (1 for the first, counting up). Setting a rate for a grade and
-- from-date that already has one moves the value it replaces into rate_version and puts the new one
-- in its place with the next number; so a rate's version count is its version number.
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
