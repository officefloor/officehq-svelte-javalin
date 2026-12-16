-- A claim's comments: one line per comment, in the order they were written. Each keeps who wrote
-- it, the sheet's today then, and its text (trimmed, never empty).
CREATE TABLE claim_comment (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id     VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    claim_id     BIGINT        NOT NULL REFERENCES claim (id),
    by_user      VARCHAR(200)  NOT NULL,
    comment_date DATE          NOT NULL,
    text         VARCHAR(2000) NOT NULL
);
CREATE INDEX claim_comment_claim ON claim_comment (claim_id, id);
