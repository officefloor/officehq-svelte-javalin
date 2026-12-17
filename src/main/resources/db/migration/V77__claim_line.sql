-- A claim's lines: a label (never blank), a quantity (a whole number, at least 1) and a unit amount
-- (two decimals). Listed in the order they were added (by id). A claim with lines has as its amount
-- the quantities times the unit amounts added up. Recorded for the as-of view like every table of a
-- sheet. The as-of triggers on the tables it references (V50) are re-created around it: adding a
-- reference to a table would leave its trigger bound to the table's intermediate copy.
DROP TRIGGER claim_undo;
DROP TRIGGER sheet_undo;
CREATE TABLE claim_line (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    claim_id BIGINT         NOT NULL REFERENCES claim (id),
    label    VARCHAR(200)   NOT NULL,
    qty      INT            NOT NULL,
    unit     DECIMAL(19, 2) NOT NULL
);
CREATE INDEX claim_line_claim ON claim_line (claim_id, id);
CREATE TRIGGER claim_line_undo AFTER INSERT, UPDATE, DELETE ON claim_line FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
