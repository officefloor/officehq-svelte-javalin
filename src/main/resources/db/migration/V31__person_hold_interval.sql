-- A person's holds: each from a date to an optional to-date (both inclusive; no to-date runs on
-- without end). A person may have several over time. Only their OPEN (or PENDING) claims dated
-- within a hold, and not bound by a statement, are left out of the live totals.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    from_date DATE NOT NULL,
    to_date   DATE,
    CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_person ON person_hold (person_id);

-- A person held before holds had dates was held over all their claims.
INSERT INTO person_hold (sheet_id, person_id, from_date, to_date)
    SELECT sheet_id, id, DATE '0001-01-01', NULL FROM person WHERE held;

ALTER TABLE person DROP COLUMN held;
