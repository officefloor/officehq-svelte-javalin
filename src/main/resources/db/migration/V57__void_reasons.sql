-- The sheet's list of void reasons: each reason at most once per sheet. While the list is not empty,
-- voiding a claim needs a reason from it, kept on the claim.
CREATE TABLE void_reason (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    reason   VARCHAR(200) NOT NULL,
    UNIQUE (sheet_id, reason)
);
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(200);
