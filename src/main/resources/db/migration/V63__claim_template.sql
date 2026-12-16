-- The sheet's claim templates: a name (stored trimmed, unique on the sheet), an amount (0.00 or more,
-- two decimals) and a note (may be empty). Saving a name again replaces its amount and note. A claim
-- made from a template copies them at that moment: later changes to the template do not alter it.
CREATE TABLE claim_template (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200)   NOT NULL,
    amount   DECIMAL(14, 2) NOT NULL CHECK (amount >= 0),
    note     VARCHAR(2000)  NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX claim_template_sheet_name ON claim_template (sheet_id, name);
