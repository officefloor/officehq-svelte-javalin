-- A claim's shares: each holder (another person on the sheet) takes the given percent (two decimals, more than
-- 0.00) of the claim's due; the shares of one claim total at most 100.00. Listed in the order they were added.
CREATE TABLE claim_share (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id  BIGINT        NOT NULL REFERENCES claim (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL,
    UNIQUE (claim_id, person_id)
);
