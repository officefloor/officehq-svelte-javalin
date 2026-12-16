-- Opening balances pasted for a person and a period: each pasted line is kept (two decimals, 0.00
-- or more). A person's carried figure for a period that is open is the sum of these added to the
-- figure worked out from their claims; a close fixes that sum into period_person_total.carried.
CREATE TABLE person_opening (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id BIGINT         NOT NULL,
    period_id BIGINT         NOT NULL,
    amount    DECIMAL(14, 2) NOT NULL
);
CREATE INDEX person_opening_period ON person_opening (period_id, person_id);
