-- A claim's shares: other people on the sheet each holding a part of it, a percent with two decimals
-- (more than 0.00; a claim's shares total at most 100.00). Each holder's due-total counts the claim's
-- due times their share divided by 100, rounded half to even; the claim's own person counts the rest.
-- Listed in the order they were added (by id). Recorded for the as-of view like every table of a
-- sheet; the triggers on the tables it references are re-created around it (see V50).
DROP TRIGGER claim_undo;
DROP TRIGGER person_undo;
DROP TRIGGER sheet_undo;
CREATE TABLE claim_share (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    claim_id  BIGINT         NOT NULL REFERENCES claim (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2)  NOT NULL,
    UNIQUE (claim_id, person_id)
);
CREATE INDEX claim_share_claim ON claim_share (claim_id, id);
CREATE TRIGGER claim_share_undo AFTER INSERT, UPDATE, DELETE ON claim_share FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER person_undo AFTER INSERT, UPDATE, DELETE ON person FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER sheet_undo AFTER INSERT, UPDATE, DELETE ON sheet FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
