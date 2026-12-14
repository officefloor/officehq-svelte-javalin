-- Opening balances pasted for a person and a period: each pasted line adds a row, and the person's
-- carried figure for the period is their claims' carried due plus the sum of their rows for it.
CREATE TABLE opening_balance (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL,
    period_id BIGINT NOT NULL,
    amount DECIMAL(14, 2) NOT NULL
);
CREATE INDEX opening_balance_sheet ON opening_balance (sheet_id, period_id, person_id);
