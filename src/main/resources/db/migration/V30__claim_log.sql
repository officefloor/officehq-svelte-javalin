-- A claim's status log: one row per status it has had, oldest first (by id). Each keeps who made
-- the change, the sheet's today then, and the claim's due as it was computed at that moment
-- (two decimals, or "n/a").
CREATE TABLE claim_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id  BIGINT       NOT NULL REFERENCES claim (id),
    status    VARCHAR(20)  NOT NULL,
    by_user   VARCHAR(200) NOT NULL,
    on_date   DATE         NOT NULL,
    due       VARCHAR(30)  NOT NULL
);
CREATE INDEX claim_log_claim ON claim_log (claim_id, id);
