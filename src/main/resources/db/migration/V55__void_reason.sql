-- The sheet's void reasons: a short text at most once per sheet (regardless of case). While a
-- sheet has any, voiding one of its claims needs one of them, kept on the claim.
CREATE TABLE void_reason (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    reason   VARCHAR(50)  NOT NULL,
    CONSTRAINT void_reason_once UNIQUE (sheet_id, reason)
);

CREATE TRIGGER void_reason_history AFTER INSERT, UPDATE, DELETE ON void_reason FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';

-- The reason a claim was voided with; NULL: voided without one (or not voided).
ALTER TABLE claim ADD COLUMN void_reason VARCHAR(50);

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
