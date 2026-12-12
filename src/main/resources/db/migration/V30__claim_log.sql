-- A claim's status log: one line per status it has had, oldest first, with who changed it, the
-- sheet's today at that moment and the claim's due as it was computed then (null: n/a).
CREATE TABLE claim_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT       NOT NULL REFERENCES claim (id),
    status    VARCHAR(20)  NOT NULL,
    by_user   VARCHAR(200) NOT NULL,
    log_date  DATE         NOT NULL,
    due       DECIMAL(19, 2)
);
CREATE INDEX claim_log_sheet ON claim_log (sheet_id, claim_id, id);
