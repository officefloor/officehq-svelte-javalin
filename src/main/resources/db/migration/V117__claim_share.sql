-- A claim shared with other people on the sheet: each holder takes a share (a percent, two
-- decimals, above 0.00) of the claim's due; the shares of one claim add up to at most 100.00.
CREATE TABLE claim_share (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL,
    claim_id  BIGINT        NOT NULL,
    person_id BIGINT        NOT NULL,
    share     DECIMAL(5, 2) NOT NULL
);
CREATE INDEX claim_share_sheet ON claim_share (sheet_id, claim_id, id);
