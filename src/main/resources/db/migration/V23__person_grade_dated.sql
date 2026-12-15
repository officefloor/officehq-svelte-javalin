-- A person's grade is dated: each row is a grade from a from-date, NULL being the beginning of
-- time (the first grade a person was given). A claim uses the grade whose from-date is the latest
-- on or before its date; the list shows the one in force on the sheet's today. At most one row per
-- (person, from_date), NULL included; PersonController replaces a matching row in one transaction.
CREATE TABLE person_grade (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    grade     CHAR(1)      NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    from_date DATE
);
CREATE INDEX person_grade_person ON person_grade (sheet_id, person_id, from_date);
INSERT INTO person_grade (sheet_id, person_id, grade, from_date)
    SELECT sheet_id, id, grade, NULL FROM person;
ALTER TABLE person DROP COLUMN grade;
