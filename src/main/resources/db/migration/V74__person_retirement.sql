-- A retired person can be unretired: their retirement is kept as a past retirement, from its
-- from-date to the day they were unretired. No claim of theirs may be dated strictly between the two.
CREATE TABLE person_retirement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    to_date   DATE         NOT NULL
);
CREATE INDEX person_retirement_person ON person_retirement (sheet_id, person_id, id);
