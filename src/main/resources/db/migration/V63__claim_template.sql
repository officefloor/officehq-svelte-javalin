-- The sheet's claim templates: a name (trimmed, one template per name on a sheet: saving a name
-- again replaces it), an amount and a note. A claim made from a template copies its amount and
-- note when it is made; it keeps no link to the template. seq keeps the order they were first saved.
CREATE TABLE claim_template (
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    name     VARCHAR(500)   NOT NULL,
    amount   DECIMAL(19, 2) NOT NULL,
    note     VARCHAR(4000)  NOT NULL,
    seq      BIGINT         AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
