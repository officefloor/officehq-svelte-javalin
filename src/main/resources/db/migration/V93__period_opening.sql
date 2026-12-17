-- Opening balances: an amount (0.00 or more) added to a person's carried figure for a period, one
-- row per pasted line. A person's opening for a period is the sum of their rows for it. Closing the
-- period fixes it into their carried figure with the rest.
CREATE TABLE period_opening (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    period_id BIGINT NOT NULL REFERENCES period (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    amount    DECIMAL(19, 2) NOT NULL,
    by_user   VARCHAR(255) NOT NULL
);
