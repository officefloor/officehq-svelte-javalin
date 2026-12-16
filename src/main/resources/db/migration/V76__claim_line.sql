-- A DRAFT claim's lines, oldest first: a label, a whole quantity (at least 1) and a unit amount.
-- A claim with lines has the quantities times the unit amounts, added up, as its amount.
CREATE TABLE claim_line (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT NOT NULL,
    label     VARCHAR(200) NOT NULL,
    qty       INT NOT NULL,
    unit      DECIMAL(19, 2) NOT NULL
);
