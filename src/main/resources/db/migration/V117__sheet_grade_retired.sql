-- A sheet's retired grades: a retired grade cannot be chosen for a new person or in an edit (by the
-- person form, the inline and bulk grade, the quick-add bar or an import). People on it keep it.
-- A grade is retired on a sheet at most once, and is not brought back.
CREATE TABLE sheet_grade_retired (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade     VARCHAR(1)   NOT NULL,
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT sheet_grade_retired_once UNIQUE (sheet_id, grade)
);
