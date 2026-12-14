-- A person's patrons: other people on the same sheet the person has named, each at most once and
-- never the person themselves. A person's backing is their patrons' due-totals added up.
CREATE TABLE person_patron (
    person_id BIGINT NOT NULL REFERENCES person (id),
    patron_id BIGINT NOT NULL REFERENCES person (id),
    PRIMARY KEY (person_id, patron_id),
    CHECK (person_id <> patron_id)
);
