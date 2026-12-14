-- A claim's status log: one line per status it has had, oldest first (by id). Each line keeps the
-- status, the user who made the change, the sheet's today then, and the claim's due as it was
-- computed at that moment (null: n/a). Adding a claim writes its DRAFT line.
CREATE TABLE claim_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT         NOT NULL REFERENCES claim (id),
    status    VARCHAR(20)    NOT NULL,
    by_user   VARCHAR(200)   NOT NULL,
    on_date   DATE,
    due       DECIMAL(14, 2)
);
CREATE INDEX claim_log_claim ON claim_log (sheet_id, claim_id, id);
