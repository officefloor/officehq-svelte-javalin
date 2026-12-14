-- A person's own terms are dated: each row is the person's terms from a date (NULL terms: none of
-- their own from that date, so their grade's or the sheet's terms apply). person.terms stays the
-- terms from the beginning of time. The terms in force on a date are those with the latest from-date
-- on or before it, else person.terms. Recording terms from a date that already has some replaces them.
CREATE TABLE person_terms (
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    terms     INT CHECK (terms IS NULL OR terms >= 0),
    CONSTRAINT person_terms_from UNIQUE (person_id, from_date)
);
