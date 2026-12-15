-- A person's past retirements: each time a retired person is unretired, their retirement is kept here
-- as from_date (the date they were retired from) to to_date (the sheet's today when they were
-- unretired). A claim dated after the from and before the to is refused, as one after a retirement is.
-- retired_on is when the retirement was recorded, for as-of views.
CREATE TABLE person_retirement (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person(id) ON DELETE CASCADE,
    from_date DATE NOT NULL,
    to_date DATE NOT NULL,
    retired_on DATE
);
CREATE INDEX person_retirement_person ON person_retirement(person_id);
