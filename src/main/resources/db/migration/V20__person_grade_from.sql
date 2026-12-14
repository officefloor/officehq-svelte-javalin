-- A person's grade is dated: each row is a grade from a date. The first grade a person was given has
-- a NULL from-date (it applies from the beginning of time). The grade in force on a date is the one
-- with the latest from-date on or before it. Recording a grade from a date that already has one
-- replaces it. person.grade is no longer kept: the grade is always read from here.
CREATE TABLE person_grade (
    person_id BIGINT     NOT NULL REFERENCES person (id),
    from_date DATE,
    grade     VARCHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    CONSTRAINT person_grade_from UNIQUE NULLS NOT DISTINCT (person_id, from_date)
);
INSERT INTO person_grade (person_id, from_date, grade) SELECT id, NULL, grade FROM person;
ALTER TABLE person DROP COLUMN grade;
