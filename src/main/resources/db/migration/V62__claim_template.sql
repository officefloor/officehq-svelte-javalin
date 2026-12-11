-- The sheet's claim templates: a name (once per sheet), an amount and a note. Saving a name again
-- replaces that template; a claim made from one copies its amount and note at that moment.
CREATE TABLE claim_template (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    name     VARCHAR(100)   NOT NULL,
    amount   DECIMAL(15, 2) NOT NULL,
    note     VARCHAR(1000)  NOT NULL,
    CONSTRAINT claim_template_once UNIQUE (sheet_id, name)
);

CREATE TRIGGER claim_template_history AFTER INSERT, UPDATE, DELETE ON claim_template FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
