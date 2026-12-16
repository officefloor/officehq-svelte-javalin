-- A person's own terms dated: each row records terms (whole days; NULL: none, so the grade's or the
-- sheet's) from a from-date. person.terms stays the terms from the beginning of time. A claim uses the
-- row with the latest from-date on or before its date, or else person.terms.
CREATE TABLE person_terms (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    terms     INT,
    CONSTRAINT person_terms_unique UNIQUE (person_id, from_date)
);
