-- A person may name other people on the same sheet as their patrons, each at most once and never
-- themselves. A person's backing is their patrons' due-totals added up (computed, not stored).
CREATE TABLE person_patron (
    person_id BIGINT NOT NULL REFERENCES person (id),
    patron_id BIGINT NOT NULL REFERENCES person (id),
    PRIMARY KEY (person_id, patron_id),
    CHECK (person_id <> patron_id)
);
