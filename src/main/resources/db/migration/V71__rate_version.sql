-- A rate is kept as versions: setting a rate for a grade and from-date that already exist keeps the
-- value it replaces as an older version (rate_version) and makes the new one the next version. The
-- rate row holds the newest version, which is the rate in force; `version` counts its versions.
ALTER TABLE rate ADD COLUMN version INT DEFAULT 1 NOT NULL;
CREATE TABLE rate_version (
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     VARCHAR(1)    NOT NULL,
    from_date DATE,
    version   INT           NOT NULL,
    rate      DECIMAL(7, 2) NOT NULL,
    to_date   DATE
);
CREATE INDEX rate_version_sheet ON rate_version (sheet_id, grade, from_date);
