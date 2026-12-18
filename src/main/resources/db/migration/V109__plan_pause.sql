-- A plan's pauses: paused on a day (the sheet's today when paused), resumed on a later day (null
-- while the plan is still paused). A plan date on or after paused_on and before resumed_on is
-- skipped: generate makes nothing for it and it is left out of the plan's next dates.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT       NOT NULL REFERENCES plan (id),
    paused_on  DATE         NOT NULL,
    resumed_on DATE
);
CREATE INDEX plan_pause_plan ON plan_pause (plan_id, id);
CREATE TRIGGER plan_pause_undo AFTER INSERT, UPDATE, DELETE ON plan_pause FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
