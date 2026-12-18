-- A person's past retirements: each from the date they were retired from to the sheet's today
-- the day they were unretired. A claim dated after the from and before the to is refused.
CREATE TABLE person_retirement (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE NOT NULL,
    to_date DATE NOT NULL
);
CREATE INDEX person_retirement_sheet ON person_retirement (sheet_id, person_id, from_date);
