-- A claim's status log: one row per status it has had (the DRAFT it was added in, then each change),
-- with the user who made the change, the sheet's today then and the claim's due as computed at that
-- moment (two decimals, or n/a). Claims made before this have no log.
CREATE TABLE claim_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id BIGINT NOT NULL REFERENCES claim (id),
    status VARCHAR(10) NOT NULL,
    by_user VARCHAR(200) NOT NULL,
    log_date DATE NOT NULL,
    due VARCHAR(20) NOT NULL
);
CREATE INDEX claim_log_claim ON claim_log (sheet_id, claim_id, id);
