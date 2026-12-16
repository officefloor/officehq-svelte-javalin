-- The people a person has named as their patrons: other people on the same sheet, each at most once.
CREATE TABLE person_patron (
    seq       BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    patron_id BIGINT NOT NULL REFERENCES person (id),
    CONSTRAINT person_patron_once UNIQUE (person_id, patron_id),
    CHECK (person_id <> patron_id)
);
