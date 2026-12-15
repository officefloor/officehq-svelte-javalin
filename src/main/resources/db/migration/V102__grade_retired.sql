-- A grade retired on a sheet: people already on it keep it, but it can no longer be chosen for a
-- new person or in an edit (the person form, the inline grade, a bulk grade, the quick-add bar or
-- an import). A grade is retired once.
CREATE TABLE grade_retired (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(10)  NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
