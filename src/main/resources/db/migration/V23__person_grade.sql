-- A person's grade is dated: a person may have several grades, each in force from its from-date
-- (a null from-date: from the beginning of time; the first grade a person is given) until the
-- next one. There is at most one grade per person and from-date (a null from-date counts as one
-- value). The person's single grade column moves here as their grade from the beginning of time.
CREATE TABLE person_grade (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    grade     VARCHAR(1)   NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    from_date DATE,
    CONSTRAINT person_grade_unique UNIQUE NULLS NOT DISTINCT (person_id, from_date)
);
CREATE INDEX person_grade_sheet ON person_grade (sheet_id);
INSERT INTO person_grade (sheet_id, person_id, grade, from_date) SELECT sheet_id, id, grade, NULL FROM person;
ALTER TABLE person DROP COLUMN grade;
