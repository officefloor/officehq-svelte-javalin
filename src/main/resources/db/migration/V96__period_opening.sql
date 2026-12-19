-- Each person's opening balance for a period: the sum of the amounts pasted for them and it. It adds
-- to their carried figure for the period (live while the period is open; fixed with it when closed).
CREATE TABLE period_opening (
    period_id BIGINT NOT NULL REFERENCES period (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    amount DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
