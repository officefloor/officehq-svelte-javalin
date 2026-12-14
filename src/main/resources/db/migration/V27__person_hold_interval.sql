-- A hold runs from a date to an optional to-date (NULL: no end), both inclusive, and a person may
-- have several holds over time. Only the person's OPEN claims dated within a hold, and not bound by
-- a statement, are left out of the live totals. A person counts as held when they have any hold.
-- person.held is no longer kept: a person held before has a hold from the beginning of time.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE,
    CONSTRAINT person_hold_order CHECK (to_date IS NULL OR to_date >= from_date)
);
INSERT INTO person_hold (person_id, from_date, to_date) SELECT id, DATE '0001-01-01', NULL FROM person WHERE held;
ALTER TABLE person DROP COLUMN held;
