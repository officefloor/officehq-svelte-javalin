-- A sheet's void reasons: while a sheet has any, a claim is voided only with one of them, which the
-- claim keeps. A reason is on a sheet's list at most once.
CREATE TABLE sheet_void_reason (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason    VARCHAR(255) NOT NULL,
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT sheet_void_reason_text UNIQUE (sheet_id, reason)
);

ALTER TABLE claim ADD COLUMN void_reason VARCHAR(255);
