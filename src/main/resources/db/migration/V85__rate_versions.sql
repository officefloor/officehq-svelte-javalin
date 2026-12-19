-- A rate is kept as versions. The rate row holds the newest version (the one in force) and its
-- version number, counting from 1. Setting a rate for a grade and from-date that already have one
-- moves the version it replaces into rate_version, unchanged, and stores the new one with the next
-- number (see RateController.store). A rate row's version is how many versions it has.
ALTER TABLE rate ADD COLUMN version INT NOT NULL DEFAULT 1;

-- The older versions of a sheet's rates: each as it was set, with its version number.
CREATE TABLE rate_version (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade VARCHAR(1) NOT NULL,
    from_date DATE,
    version INT NOT NULL,
    pct DECIMAL(7, 2) NOT NULL,
    to_date DATE
);
CREATE INDEX rate_version_sheet_grade ON rate_version (sheet_id, grade, from_date);
