-- A hold is dated: it runs from its from-date to its to-date (both inclusive; a null to-date: open
-- ended), and a person may have several holds over time. A person's OPEN or PENDING claims dated
-- within any of their holds count in no live total, unless a statement binds them. The person's
-- old held flag moves here as a hold from the sheet's today.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    to_date   DATE,
    CONSTRAINT person_hold_order CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_sheet ON person_hold (sheet_id);
INSERT INTO person_hold (sheet_id, person_id, from_date)
    SELECT p.sheet_id, p.id, COALESCE(s.today, CURRENT_DATE) FROM person p JOIN sheet s ON s.id = p.sheet_id WHERE p.held;
ALTER TABLE person DROP COLUMN held;
