-- A person's past retirements: each from the date they were retired from to the day they were
-- unretired. A claim dated after the from-date and before the to-date is refused, as one dated
-- after a retirement is.
CREATE TABLE person_retirement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    from_date DATE NOT NULL,
    to_date   DATE NOT NULL
);
CREATE INDEX person_retirement_person ON person_retirement (person_id);
