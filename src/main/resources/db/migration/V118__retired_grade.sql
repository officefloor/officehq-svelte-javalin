-- The grades retired on a sheet. A retired grade cannot be chosen for a new person or in an edit;
-- people already on it keep it.
CREATE TABLE retired_grade (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
