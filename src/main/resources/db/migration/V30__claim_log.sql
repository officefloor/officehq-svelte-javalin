-- A claim's status log: one line per status it has had, in the order it had them (including the
-- DRAFT it was added as). Each line keeps who made the change, the sheet's today then, and the
-- claim's due as it was computed at that moment ('n/a' when no rate applied).
CREATE TABLE claim_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT       NOT NULL REFERENCES claim (id),
    status    VARCHAR(20)  NOT NULL,
    by_user   VARCHAR(200) NOT NULL,
    log_date  DATE         NOT NULL,
    due       VARCHAR(30)  NOT NULL
);
CREATE INDEX claim_log_claim ON claim_log (claim_id, id);
