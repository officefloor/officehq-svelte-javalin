-- The sheet's void reasons: while a sheet has any, voiding a claim needs one of them. Each reason
-- (trimmed) is on a sheet's list once, listed in the order added.
CREATE TABLE void_reason (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason   VARCHAR(600) NOT NULL,
    position BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, reason)
);
-- The reason a claim was voided with (null when it was voided without one, or is not VOID).
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(600);
