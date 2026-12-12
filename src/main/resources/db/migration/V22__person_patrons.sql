-- A person's patrons: other people on the same sheet, each named at most once, never the person
-- themself. A person's backing is their patrons' due-totals added up.
CREATE TABLE person_patron (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    patron_id BIGINT       NOT NULL REFERENCES person (id),
    PRIMARY KEY (person_id, patron_id),
    CHECK (person_id <> patron_id)
);
CREATE INDEX person_patron_sheet ON person_patron (sheet_id, person_id);
