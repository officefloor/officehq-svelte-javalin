-- A plan can be paused and resumed. Each pause is a row: the sheet's today it was paused on and,
-- once resumed, the sheet's today it was resumed on (null while still paused). A plan date on or
-- after paused_on and before resumed_on (or with no resumed_on) is skipped: never generated.
CREATE TABLE plan_pause (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id BIGINT NOT NULL REFERENCES plan (id),
    paused_on DATE NOT NULL,
    resumed_on DATE
);
