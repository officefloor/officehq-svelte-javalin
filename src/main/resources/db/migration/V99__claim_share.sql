-- A claim's shares with other people on the sheet, in the order they were added (by id): each a
-- holder (never the claim's own person, at most once per claim) and a share percent (two decimals,
-- above 0.00; a claim's shares total at most 100.00). Each holder's due-total takes the claim's due
-- times their share / 100 (rounded half to even); the claim's own person keeps the rest.
CREATE TABLE claim_share (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT        NOT NULL REFERENCES claim (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL,
    UNIQUE (claim_id, person_id)
);
CREATE INDEX claim_share_claim ON claim_share (sheet_id, claim_id, id);
