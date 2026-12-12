-- A person's own terms are dated: each record holds the terms in force from its from-date until the
-- person's next from-date (terms_days NULL: no terms of their own from then, so their grade's or the
-- sheet's apply). Before a person's earliest from-date, person.terms_days applies (from the beginning
-- of time). One record per person and from-date.
CREATE TABLE person_terms (
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id  BIGINT       NOT NULL REFERENCES person (id),
    from_date  DATE         NOT NULL,
    terms_days INT CHECK (terms_days >= 0),
    PRIMARY KEY (person_id, from_date)
);
CREATE INDEX person_terms_sheet ON person_terms (sheet_id, person_id, from_date);
