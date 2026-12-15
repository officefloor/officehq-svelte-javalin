-- A DRAFT claim's lines: a label, a whole quantity (at least 1) and a unit amount (two decimals), listed in the
-- order they were added. A claim with lines has the quantities times the unit amounts added up as its amount.
CREATE TABLE claim_line (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT NOT NULL,
    label VARCHAR(255) NOT NULL,
    qty INT NOT NULL,
    unit DECIMAL(19, 2) NOT NULL
);
CREATE INDEX claim_line_claim ON claim_line (claim_id, id);
