-- A sheet's claim templates: a name (each on the sheet once), an amount and a note. A claim made
-- from a template copies its amount and note at that moment.
CREATE TABLE claim_template (
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200)   NOT NULL,
    amount   DECIMAL(19, 2) NOT NULL,
    note     VARCHAR(2000)  NOT NULL,
    added    BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
