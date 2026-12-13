-- A plan may be paused and resumed. Each pause is a row: paused_on is the sheet's today when it was
-- paused, resumed_on the sheet's today when it was resumed (NULL while still paused). A plan date on
-- or after paused_on and before resumed_on is skipped: generate makes nothing for it.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL,
    plan_id    BIGINT NOT NULL,
    paused_on  DATE NOT NULL,
    resumed_on DATE
);
