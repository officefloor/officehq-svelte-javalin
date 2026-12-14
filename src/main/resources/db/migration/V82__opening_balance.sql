-- Opening balances pasted onto a sheet: each line adds its amount (0.00 or more) to a person's
-- carried figure for a period. A person's opening for a period is the sum of their rows for it.
CREATE TABLE opening_balance (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    period_id BIGINT         NOT NULL REFERENCES period (id),
    amount    DECIMAL(19, 2) NOT NULL,
    CHECK (amount >= 0)
);
CREATE INDEX opening_balance_sheet ON opening_balance (sheet_id);
