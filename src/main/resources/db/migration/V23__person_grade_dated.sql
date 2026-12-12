-- A person's grade is dated: each record holds a grade in force from its from-date (NULL: from the
-- beginning of time, the first grade the person was given) until the person's next from-date. One
-- record per person and from-date (enforced by the server, since NULL from-dates are distinct in a
-- unique key). The grades a person already had apply from the beginning of time.
CREATE TABLE person_grade (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    grade     CHAR(1)      NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    from_date DATE
);
CREATE INDEX person_grade_sheet ON person_grade (sheet_id, person_id, from_date);
INSERT INTO person_grade (sheet_id, person_id, grade, from_date) SELECT sheet_id, id, grade, NULL FROM person;
ALTER TABLE person DROP COLUMN grade;
