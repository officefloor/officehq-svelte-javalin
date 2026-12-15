-- A sheet's retired grades: a retired grade cannot be chosen for a new person or in an edit (people
-- already on it keep it). A grade is retired on a sheet at most once.
CREATE TABLE grade_retired (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
