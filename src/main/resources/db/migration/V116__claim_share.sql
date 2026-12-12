-- A claim can be shared with other people on its sheet: each holder takes a percent (two decimals)
-- of the claim's due into their own figures; the claim's own person keeps the rest.
CREATE TABLE claim_share (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    claim_id BIGINT NOT NULL,
    person_id BIGINT NOT NULL,
    share_pct DECIMAL(5, 2) NOT NULL,
    CONSTRAINT claim_share_once UNIQUE (claim_id, person_id)
);
CREATE INDEX claim_share_sheet ON claim_share (sheet_id);
