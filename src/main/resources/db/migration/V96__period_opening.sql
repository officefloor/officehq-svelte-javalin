-- Opening balances pasted for a person and a period: each adds its amount to the person's carried
-- figure for that period (summed over every row for the pair).
CREATE TABLE period_opening (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    period_id BIGINT         NOT NULL,
    person_id BIGINT         NOT NULL,
    amount    DECIMAL(19, 2) NOT NULL
);
CREATE INDEX period_opening_sheet ON period_opening (sheet_id, period_id);
