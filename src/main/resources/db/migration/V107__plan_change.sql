-- A plan's amount changes: each made on the sheet's today with the new amount, which the plan's
-- amount then holds. Claims already generated keep the amount they were made with.
CREATE TABLE plan_change (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    plan_id     BIGINT         NOT NULL REFERENCES plan (id),
    changed_on  DATE           NOT NULL,
    amount      DECIMAL(19, 2) NOT NULL,
    by_user     VARCHAR(255)   NOT NULL
);
CREATE INDEX plan_change_plan ON plan_change (plan_id, id);
