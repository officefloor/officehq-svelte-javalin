-- A sheet's claim templates: a name, an amount and a note a claim can be added with. A name is on a
-- sheet at most once; saving it again replaces the template. A claim made from a template copies
-- its amount and note, so a later change to the template does not touch it.
CREATE TABLE claim_template (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(255) NOT NULL,
    amount    DECIMAL(19, 2) NOT NULL,
    note      VARCHAR(2000) NOT NULL,
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT claim_template_name UNIQUE (sheet_id, name)
);
