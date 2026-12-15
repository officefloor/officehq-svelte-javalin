-- The sheet's void reasons: while a sheet has any, a claim is voided only with one chosen from them.
-- A reason (trimmed) is on a sheet's list at most once; added_seq keeps the order they were added in.
CREATE TABLE void_reason (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason    VARCHAR(255) NOT NULL,
    added_seq BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, reason)
);
-- The reason a claim was voided with; null when it was voided without one (or is not void).
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(255);
