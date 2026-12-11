-- A person's grade is dated: person.grade is the first grade they were given, in force from the
-- beginning of time; each person_grade row is a grade in force from its from-date until the next
-- one. A person and from-date have one grade; recording it again replaces it.
CREATE TABLE person_grade (
    person_id BIGINT  NOT NULL REFERENCES person (id),
    from_date DATE    NOT NULL,
    grade     CHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    PRIMARY KEY (person_id, from_date)
);
