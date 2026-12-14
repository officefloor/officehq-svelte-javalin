-- A plan's pauses: paused on paused_on, resumed on resumed_on (NULL while still paused). A plan
-- date on or after paused_on and before resumed_on is skipped. At most one pause is open at a time.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL,
    plan_id    BIGINT       NOT NULL REFERENCES plan (id),
    paused_on  DATE         NOT NULL,
    resumed_on DATE
);
