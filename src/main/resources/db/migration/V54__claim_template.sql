-- The sheet's claim templates: a name (trimmed, one template per name on a sheet), an amount and a
-- note. Saving a name again replaces its amount and note; claims made from a template copy them, so
-- a later change to the template leaves those claims as they were. Listed in the order first saved.
CREATE TABLE claim_template (
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    name     VARCHAR(600)   NOT NULL,
    amount   DECIMAL(14, 2) NOT NULL CHECK (amount >= 0),
    note     VARCHAR(2000)  NOT NULL DEFAULT '',
    position BIGINT         NOT NULL,
    PRIMARY KEY (sheet_id, name)
);
