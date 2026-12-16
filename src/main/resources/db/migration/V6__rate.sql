-- The sheet's rate for each grade: a percent with two decimals (0.00 or more). A grade with no
-- row has no rate; setting a grade's rate again replaces it.
CREATE TABLE rate (
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    grade    CHAR(1)        NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    pct      DECIMAL(19, 2) NOT NULL CHECK (pct >= 0),
    PRIMARY KEY (sheet_id, grade)
);
