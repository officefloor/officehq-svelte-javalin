-- A person's past retirements: each from the date they were retired from to the day they were
-- unretired. A claim dated after the from and before the to of one is refused, as a claim after a
-- retirement is.
CREATE TABLE person_retirement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE   NOT NULL
);
CREATE INDEX person_retirement_person ON person_retirement (person_id, id);
