-- A person's past retirements: each runs from the date they were retired from to the sheet's today
-- on which they were unretired. A claim dated after the from-date and before the to-date of one is
-- refused, as a claim dated after a current retirement is.
CREATE TABLE person_retirement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    to_date   DATE   NOT NULL
);
