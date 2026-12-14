-- A person's own terms are dated: besides the terms in person.terms (from the beginning of time),
-- a person may have terms recorded from a from-date, each in force from it until the next one.
-- A null terms here records "none" from that date: the grade's or the sheet's terms apply.
-- There is at most one record per person and from-date.
CREATE TABLE person_terms (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    terms     INT CHECK (terms >= 0),
    CONSTRAINT person_terms_unique UNIQUE (person_id, from_date)
);
CREATE INDEX person_terms_sheet ON person_terms (sheet_id);
