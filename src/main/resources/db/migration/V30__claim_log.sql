-- A claim's status log: one row per status it has had (DRAFT when it was added, then each change),
-- with who made the change, the sheet's today then and the claim's due as computed at that moment
-- ('n/a' when it had none). Listed oldest first by id.
CREATE TABLE claim_log (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id BIGINT       NOT NULL REFERENCES claim (id),
    status   VARCHAR(10)  NOT NULL,
    by_user  VARCHAR(200) NOT NULL,
    on_date  DATE         NOT NULL,
    due      VARCHAR(40)  NOT NULL
);
CREATE INDEX claim_log_claim ON claim_log (claim_id, id);
