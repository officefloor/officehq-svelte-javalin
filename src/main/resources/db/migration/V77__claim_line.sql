-- A DRAFT claim's lines: a label (trimmed, never blank), a whole quantity of at least 1 and a unit
-- amount (two decimals); seq keeps the order they were added. A claim with lines has as its amount
-- the quantities times the unit amounts added up.
CREATE TABLE claim_line (
    seq      BIGINT        AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    claim_id BIGINT        NOT NULL REFERENCES claim (id) ON DELETE CASCADE,
    label    VARCHAR(4000) NOT NULL,
    qty      INT           NOT NULL,
    unit     DECIMAL(19, 2) NOT NULL
);
CREATE INDEX claim_line_claim ON claim_line (sheet_id, claim_id, seq);
