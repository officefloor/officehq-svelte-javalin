-- A DRAFT claim's lines, in the order they were added: a label (trimmed, never empty), a quantity
-- (a whole number, at least 1) and a unit amount (two decimals). A claim with lines has as its
-- amount the quantities times the unit amounts added up.
CREATE TABLE claim_line (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT         NOT NULL REFERENCES claim (id),
    label     VARCHAR(200)   NOT NULL,
    qty       INT            NOT NULL CHECK (qty >= 1),
    unit      DECIMAL(19, 2) NOT NULL CHECK (unit >= 0)
);
CREATE INDEX claim_line_claim ON claim_line (claim_id, id);
