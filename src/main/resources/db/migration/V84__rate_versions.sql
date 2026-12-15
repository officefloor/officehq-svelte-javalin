-- A rate is kept as versions. The rate row holds the newest version (the one in force) and its
-- number, counting from 1; setting a rate for a grade and from-date that already exist moves the
-- value it replaces into rate_version and adds the next version.
ALTER TABLE rate ADD COLUMN version INT DEFAULT 1 NOT NULL;
CREATE TABLE rate_version (
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade     VARCHAR(1)    NOT NULL,
    from_date DATE,
    from_key  DATE GENERATED ALWAYS AS (COALESCE(from_date, DATE '0001-01-01')),
    version   INT           NOT NULL,
    pct       DECIMAL(7, 2) NOT NULL,
    to_date   DATE,
    PRIMARY KEY (sheet_id, grade, from_key, version)
);
