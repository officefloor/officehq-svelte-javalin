-- The sheet's claim templates: a name (trimmed, at most one per sheet), an amount and a note. A claim
-- made from a template copies its amount and note at that moment; nothing links the claim back to it.
CREATE TABLE claim_template (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(255) NOT NULL,
    amount    DECIMAL(19, 2) NOT NULL,
    note      VARCHAR(2000) NOT NULL,
    added_seq BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
