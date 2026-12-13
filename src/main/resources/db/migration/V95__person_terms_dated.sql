-- A person's own terms may be dated: terms recorded from a from-date are in force from it (the
-- latest from-date on or before a date wins); before every from-date the person's terms column
-- applies (their terms from the beginning of time). A null terms is terms cleared from that date:
-- the person's claims then take the terms of their grade (or the sheet's).
CREATE TABLE person_terms (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    person_id BIGINT       NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    from_date DATE         NOT NULL,
    terms     INT,
    UNIQUE (person_id, from_date)
);
CREATE INDEX person_terms_sheet ON person_terms (sheet_id);
