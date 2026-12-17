-- A claim shared with other people of its sheet: one row per holder, in the order shared. Each holds
-- a share (two decimals, more than 0.00) of the claim's due; a claim's shares add up to at most 100.00,
-- and neither its own person nor a person already holding a share is a holder.
CREATE TABLE claim_share (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT        NOT NULL REFERENCES claim (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL,
    UNIQUE (claim_id, person_id)
);
CREATE INDEX claim_share_sheet ON claim_share (sheet_id, id);
