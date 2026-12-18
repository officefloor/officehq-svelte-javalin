-- A sheet's void reasons: while the list is not empty, a void must name one of them, kept on the
-- claim (NULL for a claim voided without one, or not voided).
CREATE TABLE void_reason (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason VARCHAR(500) NOT NULL,
    seq INT NOT NULL,
    PRIMARY KEY (sheet_id, reason)
);
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(500);
