-- A person's patrons: other people on the same sheet they named, each at most once.
CREATE TABLE person_patron (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    patron_id BIGINT       NOT NULL REFERENCES person (id),
    UNIQUE (person_id, patron_id),
    CHECK (person_id <> patron_id)
);
CREATE INDEX person_patron_sheet ON person_patron (sheet_id);
