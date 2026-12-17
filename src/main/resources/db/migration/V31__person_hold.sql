-- A hold has a from-date and an optional to-date (open-ended when empty), and a person may have
-- several holds over time. Only the person's OPEN (and PENDING) claims dated within a hold, and not
-- bound by a statement, are left out of the live totals. A person is shown held while they have any hold.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE
);
CREATE INDEX person_hold_person ON person_hold (person_id, from_date);
-- A person held before keeps a hold that covers every claim date.
INSERT INTO person_hold (person_id, from_date, to_date)
    SELECT id, DATE '0001-01-01', NULL FROM person WHERE held;
ALTER TABLE person DROP COLUMN held;
