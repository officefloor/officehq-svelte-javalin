-- A claim's comments: who wrote each, the sheet's today when it was written and its text (never
-- blank). Listed oldest first by id. Recorded for the as-of view like every table of a sheet.
-- The as-of triggers on the tables it references (V50) are re-created around it: adding a reference
-- to a table would leave its trigger bound to the table's intermediate copy.
DROP TRIGGER claim_undo;
DROP TRIGGER sheet_undo;
CREATE TABLE claim_comment (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    claim_id BIGINT        NOT NULL REFERENCES claim (id),
    by_user  VARCHAR(200)  NOT NULL,
    on_date  DATE          NOT NULL,
    text     VARCHAR(2000) NOT NULL
);
CREATE INDEX claim_comment_claim ON claim_comment (claim_id, id);
CREATE TRIGGER claim_comment_undo AFTER INSERT, UPDATE, DELETE ON claim_comment FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
