-- The sheet's list of void reasons: while it is not empty, voiding a claim needs one of them.
-- A reason (trimmed) is on a sheet's list at most once; seq keeps the order they were added.
CREATE TABLE void_reason (
    sheet_id VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    reason   VARCHAR(4000) NOT NULL,
    seq      BIGINT        AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, reason)
);
-- The reason a claim was voided with (null: none given).
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(4000);
