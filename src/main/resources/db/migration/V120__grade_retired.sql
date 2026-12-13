-- The grades retired on a sheet: a retired grade cannot be chosen for a new person or in an edit,
-- though the people already on it keep it.
CREATE TABLE grade_retired (
    sheet_id   VARCHAR(200) NOT NULL,
    grade      VARCHAR(1)   NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
