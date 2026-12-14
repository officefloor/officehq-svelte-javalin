-- A sheet's rate for each grade: a percent with two decimals, 0.00 or more. A grade without a row
-- has no rate, which makes its claims' due n/a.
CREATE TABLE rate (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    rate     DECIMAL(7, 2) NOT NULL CHECK (rate >= 0),
    PRIMARY KEY (sheet_id, grade)
);
