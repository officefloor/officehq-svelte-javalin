-- A retired grade: people on it keep it, but it cannot be chosen for a new person or in an edit.
CREATE TABLE grade_retired (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
