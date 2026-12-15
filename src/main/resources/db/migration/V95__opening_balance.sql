-- Opening balances pasted onto a sheet: each row adds its amount to the person's carried figure for the
-- period (an open period's carried figure is its claims carried in plus these; a closed one fixes the sum).
CREATE TABLE opening_balance (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(255)   NOT NULL,
    period_id BIGINT         NOT NULL REFERENCES period (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    amount    DECIMAL(14, 2) NOT NULL
);
CREATE INDEX opening_balance_period ON opening_balance (period_id);
