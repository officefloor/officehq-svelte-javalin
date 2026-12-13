-- A person's past retirements: each from the date they were retired from to the day they were
-- unretired. A claim dated after the from and before the to of one is refused.
CREATE TABLE person_retirement (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id    BIGINT       NOT NULL REFERENCES person (id),
    retired_from DATE         NOT NULL,
    retired_to   DATE         NOT NULL
);
CREATE INDEX person_retirement_sheet ON person_retirement (sheet_id, person_id);

-- An unretirement is recorded in the retirement history as no date (not retired from then).
ALTER TABLE retire_history ALTER COLUMN retired_from SET NULL;
