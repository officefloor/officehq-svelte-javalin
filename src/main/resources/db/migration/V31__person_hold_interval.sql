-- A person's holds: each from a date (inclusive) to an optional date (inclusive; null: open-ended).
-- A person may have several over time. Their OPEN and PENDING claims dated within a hold, and not
-- bound by a statement, count in no live total; their other claims count as usual.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE,
    CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_person ON person_hold (person_id, id);
-- A person held before keeps a hold covering every date.
INSERT INTO person_hold (person_id, from_date) SELECT id, DATE '0001-01-01' FROM person WHERE held;
ALTER TABLE person DROP COLUMN held;
