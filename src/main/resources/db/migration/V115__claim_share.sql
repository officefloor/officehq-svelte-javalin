-- A claim's shares: other people on the sheet each holding a part of the claim's due, as a percent
-- (two decimals, more than 0.00; a claim's shares total at most 100.00). seq keeps the order they
-- were added. A holder's due-total counts the claim's due times their share divided by 100, rounded
-- half to even; the claim's own person keeps the rest.
CREATE TABLE claim_share (
    seq       BIGINT         AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT         NOT NULL REFERENCES claim (id) ON DELETE CASCADE,
    person_id BIGINT         NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    share     DECIMAL(5, 2)  NOT NULL
);
CREATE INDEX claim_share_claim ON claim_share (sheet_id, claim_id, seq);
