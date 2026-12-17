-- A person's grade is dated: each save records a grade from a from-date, keeping the ones already
-- recorded. The first grade a person was given has no from-date: it applies from the beginning of
-- time. The grade in force on a date is the one whose from-date is the latest on or before it. At
-- most one grade per person and from-date: the start key stands for an empty from-date.
CREATE TABLE person_grade (
    person_id BIGINT  NOT NULL REFERENCES person (id),
    from_date DATE,
    from_key  DATE GENERATED ALWAYS AS (COALESCE(from_date, DATE '0001-01-01')) NOT NULL,
    grade     CHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    PRIMARY KEY (person_id, from_key)
);
INSERT INTO person_grade (person_id, from_date, grade) SELECT id, NULL, grade FROM person;
-- person.grade is no longer read: it keeps the first grade given, for the record.
