-- A plan's pauses: paused on a day and, once resumed, resumed on a later (or the same) day. A plan
-- date on or after paused_on and before resumed_on (or with no resumed_on yet) is skipped: generate
-- makes nothing for it and the plan's next dates leave it out. At most one pause of a plan is open.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id    BIGINT NOT NULL REFERENCES plan (id),
    paused_on  DATE   NOT NULL,
    resumed_on DATE
);
CREATE INDEX plan_pause_plan ON plan_pause (plan_id, id);

CREATE TRIGGER plan_pause_history AFTER INSERT, UPDATE, DELETE ON plan_pause FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
