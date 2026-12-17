-- The sheet's void reasons: while a sheet has any, voiding a claim needs one of them, kept on the claim.
CREATE TABLE sheet_void_reason (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    reason VARCHAR(200) NOT NULL,
    CONSTRAINT sheet_void_reason_unique UNIQUE (sheet_id, reason)
);
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(200);
