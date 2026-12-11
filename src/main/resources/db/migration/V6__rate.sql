-- A sheet's rate for each grade: a percent of 0.00 or more with two decimals. Setting a grade's
-- rate again replaces it. A grade with no row has no rate.
CREATE TABLE rate (
    sheet_id VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    grade    CHAR(1)       NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    pct      DECIMAL(9, 2) NOT NULL CHECK (pct >= 0),
    PRIMARY KEY (sheet_id, grade)
);
