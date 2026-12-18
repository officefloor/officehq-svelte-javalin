-- A sheet's claim templates: a name (trimmed, unique on its sheet; saving it again replaces it),
-- an amount (two decimals, not below zero) and a note. A claim made from one copies its amount and
-- note when it is made; it keeps no link to the template.
CREATE TABLE claim_template (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name VARCHAR(500) NOT NULL,
    amount DECIMAL(19, 2) NOT NULL,
    note VARCHAR(2000) NOT NULL,
    seq INT NOT NULL,
    PRIMARY KEY (sheet_id, name)
);
