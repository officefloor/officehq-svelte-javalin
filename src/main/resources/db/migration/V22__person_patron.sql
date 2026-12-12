-- The people a person has named as their patrons: other people on the same sheet, each at most once.
CREATE TABLE person_patron (
    sheet_id  VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    patron_id BIGINT NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    PRIMARY KEY (person_id, patron_id),
    CHECK (person_id <> patron_id)
);
