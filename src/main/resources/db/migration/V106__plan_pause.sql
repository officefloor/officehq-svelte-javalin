-- A plan's pauses: paused on a day (the sheet's today) and resumed on a later one (null while still paused).
-- A plan date on or after paused_on and before resumed_on is skipped: nothing is generated for it.
CREATE TABLE plan_pause (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT       NOT NULL REFERENCES plan (id),
    paused_on  DATE         NOT NULL,
    resumed_on DATE
);
