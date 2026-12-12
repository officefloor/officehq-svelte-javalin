-- A sheet's void reasons: each on the list once. While the list is not empty, voiding a claim needs
-- a reason chosen from it; the reason is kept on the claim.
CREATE TABLE void_reason (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason   VARCHAR(200) NOT NULL,
    added    BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, reason)
);
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(200);
