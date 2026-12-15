-- A claim's status log: one row per status it has had, in the order they happened. Each keeps who made
-- the change, the sheet's today when it was made and the claim's due as it was computed then (null for n/a).
CREATE TABLE claim_log (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id BIGINT       NOT NULL REFERENCES claim (id),
    status   VARCHAR(20)  NOT NULL,
    by_user  VARCHAR(200) NOT NULL,
    log_date DATE         NOT NULL,
    due      DECIMAL(14, 2)
);
CREATE INDEX claim_log_claim ON claim_log (sheet_id, claim_id, id);
