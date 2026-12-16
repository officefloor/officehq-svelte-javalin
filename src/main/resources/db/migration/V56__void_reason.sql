-- The sheet's void reasons, in the order they were added: while a sheet has any, voiding a claim
-- needs one of them, kept on the claim (null for a claim voided without one, or not voided).
CREATE TABLE void_reason (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason   VARCHAR(200) NOT NULL,
    UNIQUE (sheet_id, reason)
);

ALTER TABLE claim ADD COLUMN void_reason VARCHAR(200);
