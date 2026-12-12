-- A plan's pauses: paused on paused_on (the sheet's today then), resumed on resumed_on (NULL while
-- still paused). A plan date on or after paused_on and before resumed_on is skipped.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id    BIGINT NOT NULL REFERENCES plan (id),
    paused_on  DATE   NOT NULL,
    resumed_on DATE
);
CREATE INDEX plan_pause_plan ON plan_pause (plan_id, id);
