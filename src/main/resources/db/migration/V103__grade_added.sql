-- A grade added to a sheet, beside the standing A, B and C: a code of one to three capital letters
-- that is not yet a grade on the sheet. The sheet's grades are A, B and C, then the added ones in the
-- order they were added (position).
CREATE TABLE sheet_grade (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(3)   NOT NULL,
    position INT          NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
