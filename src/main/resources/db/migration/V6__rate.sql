-- A sheet's rate for a grade: a percent with two decimals. A grade has at most one rate per sheet;
-- a grade with no row has no rate.
CREATE TABLE rate (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade VARCHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    pct DECIMAL(7, 2) NOT NULL CHECK (pct >= 0),
    PRIMARY KEY (sheet_id, grade)
);
