-- A person's own terms are dated: person.terms are the terms in force from the beginning of time
-- (null: none); each later terms recorded from a date is a person_terms row (days null: none from
-- then on). On a date, the terms in force are those with the latest from-date on or before it, else
-- person.terms. There is at most one row per person and from-date: recording another replaces it.
CREATE TABLE person_terms (
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    days      INT,
    PRIMARY KEY (person_id, from_date)
);
