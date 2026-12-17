-- The sheet's claim templates: a name, an amount and a note a claim can be added from. Saving a
-- name again replaces that template; a claim made from it copies its amount and note at that moment.
CREATE TABLE claim_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    name VARCHAR(200) NOT NULL,
    amount DECIMAL(14, 2) NOT NULL,
    note VARCHAR(2000) NOT NULL,
    CONSTRAINT claim_template_unique UNIQUE (sheet_id, name)
);
