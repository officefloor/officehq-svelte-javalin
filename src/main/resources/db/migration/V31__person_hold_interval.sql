-- A hold runs from its from-date to its to-date (inclusive; NULL: open-ended), and a person may have
-- several over time. Only a person's OPEN (and PENDING) claims dated within one of their holds, and
-- not bound by a statement, are left out of the live totals.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    to_date   DATE,
    CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_person ON person_hold (sheet_id, person_id, id);
-- A hold made before holds were dated covered every date.
INSERT INTO person_hold (sheet_id, person_id, from_date)
    SELECT sheet_id, id, DATE '1900-01-01' FROM person WHERE held;
ALTER TABLE person DROP COLUMN held;
