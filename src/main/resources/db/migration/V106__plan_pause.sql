-- A plan's pauses: paused on the sheet's today, resumed (null while still paused) on the sheet's
-- today. A plan date on or after paused_on and before resumed_on is skipped, not postponed.
CREATE TABLE plan_pause (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id     BIGINT       NOT NULL REFERENCES plan (id),
    paused_on   DATE         NOT NULL,
    resumed_on  DATE
);
CREATE INDEX plan_pause_plan ON plan_pause (plan_id, id);
