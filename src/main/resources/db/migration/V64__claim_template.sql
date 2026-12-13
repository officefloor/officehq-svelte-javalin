-- The sheet's claim templates: a name (at most once per sheet), an amount and a note. A claim made
-- from a template copies its amount and note at that moment.
CREATE TABLE claim_template (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    name     VARCHAR(200) NOT NULL,
    amount   DECIMAL(15, 2) NOT NULL,
    note     VARCHAR(2000) NOT NULL,
    UNIQUE (sheet_id, name)
);
