-- A claim's status log: one line per status it has had, oldest first, with who moved it, the sheet's
-- today then, and the claim's due as it was shown at that moment ('n/a' when there was none).
CREATE TABLE claim_log (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    claim_id  BIGINT       NOT NULL,
    status    VARCHAR(20)  NOT NULL,
    by_user   VARCHAR(200) NOT NULL,
    on_date   DATE         NOT NULL,
    due       VARCHAR(40)  NOT NULL
);
CREATE INDEX claim_log_sheet ON claim_log (sheet_id, claim_id, id);
