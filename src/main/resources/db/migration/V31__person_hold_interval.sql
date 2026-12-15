-- A hold is dated: from a from-date to an optional to-date (both inclusive; no to-date: open-ended),
-- and a person may have several over time. Only a person's OPEN (or PENDING) claims dated within one
-- of their holds, and not bound by a statement, are left out of the live totals. A person who was
-- held before holds were dated is held from the beginning of their sheet's today.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    to_date   DATE,
    CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_person ON person_hold (sheet_id, person_id, from_date);
INSERT INTO person_hold (sheet_id, person_id, from_date, to_date)
    SELECT p.sheet_id, p.id, DATE '0001-01-01', NULL FROM person p WHERE p.held;
ALTER TABLE person DROP COLUMN held;
