-- A person's own terms may be dated: each row gives their terms (whole business days; null for
-- none, when their grade's terms, else the sheet's, apply) from a date on, until their next later
-- from-date. One row per person per from-date: a save on the same from-date replaces it. Before
-- their first row (or with none), person.terms applies: their terms from the beginning of time.
CREATE TABLE person_terms (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE NOT NULL,
    terms INT
);
CREATE UNIQUE INDEX person_terms_from ON person_terms (sheet_id, person_id, from_date);
