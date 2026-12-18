-- A person's grade is dated: each row is a grade from a date on, until the person's next later
-- from-date. The first grade a person was given has no from-date (null) and applies from the
-- beginning of time. A person has at most one grade per from-date (null included), kept by
-- PersonController, which replaces it. person.grade is no longer read.
CREATE TABLE person_grade (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    grade VARCHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    from_date DATE
);
CREATE INDEX person_grade_sheet ON person_grade (sheet_id, person_id, from_date);
INSERT INTO person_grade (sheet_id, person_id, grade, from_date) SELECT sheet_id, id, grade, NULL FROM person;
