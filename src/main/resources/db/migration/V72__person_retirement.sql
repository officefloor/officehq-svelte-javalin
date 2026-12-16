-- A retired person can be unretired: their retirement is kept as a past retirement, from its
-- from-date to the day they were unretired (the sheet's today then), and retired_from is cleared.
-- A person may have several past retirements. No claim dated after the from and before the to of
-- a past retirement can be added.
CREATE TABLE person_retirement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    from_date DATE         NOT NULL,
    to_date   DATE         NOT NULL
);
CREATE INDEX person_retirement_person ON person_retirement (sheet_id, person_id, from_date);
