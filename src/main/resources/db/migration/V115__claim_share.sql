-- A claim's shares: another person on the sheet holding a percent (two decimals, above 0.00) of
-- its due. The shares of a claim total at most 100.00, and a person holds at most one per claim.
CREATE TABLE claim_share (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT NOT NULL,
    person_id BIGINT NOT NULL,
    share     DECIMAL(5, 2) NOT NULL,
    UNIQUE (sheet_id, claim_id, person_id)
);
