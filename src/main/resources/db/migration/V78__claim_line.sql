-- A DRAFT claim's lines, oldest first: a label, a whole quantity (at least 1) and a unit amount.
-- While a claim has lines, its amount is the sum of quantity times unit amount over them.
CREATE TABLE claim_line (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)   NOT NULL,
    claim_id BIGINT         NOT NULL,
    label    VARCHAR(200)   NOT NULL,
    qty      INT            NOT NULL,
    unit     DECIMAL(14, 2) NOT NULL
);
CREATE INDEX claim_line_sheet ON claim_line (sheet_id, claim_id, id);
