-- A person's past retirements: each ran from its from-date (the person's retired_from then) to the
-- day they were unretired. No claim of the person may be dated after its from and before its to.
CREATE TABLE person_retirement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE   NOT NULL
);
CREATE INDEX person_retirement_person ON person_retirement (person_id, from_date);

CREATE TRIGGER person_retirement_history AFTER INSERT, UPDATE, DELETE ON person_retirement FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
