-- A plan's amount changes: on a day (the sheet's today when changed) the plan's amount became
-- `amount`. The plan's own amount is its current one; claims already generated keep theirs.
CREATE TABLE plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT         NOT NULL REFERENCES plan (id),
    changed_on DATE           NOT NULL,
    amount     DECIMAL(14, 2) NOT NULL
);
CREATE INDEX plan_change_plan ON plan_change (plan_id, id);
CREATE TRIGGER plan_change_undo AFTER INSERT, UPDATE, DELETE ON plan_change FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
