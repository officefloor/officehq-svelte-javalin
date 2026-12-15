-- A hold now runs from a from-date to an optional to-date (open-ended when none), and a person may
-- have several over time. Only a person's OPEN (and PENDING) claims dated within one of their holds,
-- and not bound by a statement, are left out of the live totals. A person "is on hold" when they have
-- any hold. A person held before this change keeps a hold that covers every one of their claims.
CREATE TABLE person_hold (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE,
    CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX person_hold_person ON person_hold (person_id, id);

INSERT INTO person_hold (person_id, from_date)
SELECT p.id, LEAST(s.today, COALESCE((SELECT MIN(c.claim_date) FROM claim c WHERE c.person_id = p.id), s.today))
FROM person p JOIN sheet s ON s.id = p.sheet_id
WHERE p.held;

ALTER TABLE person DROP COLUMN held;
