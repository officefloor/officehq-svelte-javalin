-- A sheet's retired grades: a retired grade cannot be chosen for a new person or in an edit; the
-- people already on it keep it.
CREATE TABLE retired_grade (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade VARCHAR(1) NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
