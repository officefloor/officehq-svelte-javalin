-- A person's grade is dated: person.grade is the first grade they were given, in force from the
-- beginning of time; each later grade recorded from a date is a person_grade row. On a date, the
-- grade in force is the one with the latest from-date on or before it, else person.grade. There is
-- at most one dated grade per person and from-date: recording another replaces it.
CREATE TABLE person_grade (
    person_id BIGINT     NOT NULL REFERENCES person (id),
    from_date DATE       NOT NULL,
    grade     VARCHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    PRIMARY KEY (person_id, from_date)
);
