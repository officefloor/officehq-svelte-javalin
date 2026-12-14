-- A plan's pauses: each from the sheet's today when it was paused (paused_on) to the sheet's today
-- when it was resumed (resumed_on, NULL while still paused). A plan date on or after paused_on and
-- before resumed_on is skipped: generate makes nothing for it and the plan's next dates leave it out.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id    BIGINT       NOT NULL REFERENCES plan (id),
    sheet_id   VARCHAR(200) NOT NULL,
    paused_on  DATE         NOT NULL,
    resumed_on DATE
);
CREATE INDEX plan_pause_plan ON plan_pause (plan_id);
