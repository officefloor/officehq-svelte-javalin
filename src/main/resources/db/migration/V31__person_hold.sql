-- A person's holds: each runs from its from-date to its to-date (both inclusive; no to-date: open
-- ended). A person may have several over time. The OPEN (and PENDING) claims of a person dated
-- within one of their holds count in no live total, unless a statement binds them.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE,
    CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_person ON person_hold (person_id, from_date);

-- A person held before holds were dated was held over every date.
INSERT INTO person_hold (person_id, from_date)
    SELECT id, DATE '0001-01-01' FROM person WHERE held;
ALTER TABLE person DROP COLUMN held;
