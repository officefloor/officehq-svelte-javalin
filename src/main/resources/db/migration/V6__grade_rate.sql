-- The sheet's rate for each grade: a percent with two decimals (0.00 or more). A grade with no
-- row has no rate, and its claims' due shows n/a.
CREATE TABLE grade_rate (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    rate     DECIMAL(7, 2) NOT NULL CHECK (rate >= 0),
    PRIMARY KEY (sheet_id, grade)
);
