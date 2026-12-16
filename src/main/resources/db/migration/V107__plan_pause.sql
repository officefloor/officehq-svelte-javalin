-- A plan's pauses: the sheet's today it was paused on and, once resumed, the sheet's today it was
-- resumed on (null while still paused). A plan date on or after paused_on and before resumed_on is
-- skipped: generate makes nothing for it. A plan has at most one open pause.
CREATE TABLE claim_plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT       NOT NULL REFERENCES claim_plan (id) ON DELETE CASCADE,
    paused_on  DATE         NOT NULL,
    resumed_on DATE
);
CREATE INDEX claim_plan_pause_plan ON claim_plan_pause (plan_id);
