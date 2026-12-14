-- A plan's amount changes, oldest first by id: on changed_on (the sheet's today) the plan's amount
-- became amount. plan.amount holds the current amount; claims already generated keep theirs.
CREATE TABLE plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL,
    plan_id    BIGINT         NOT NULL REFERENCES plan (id),
    changed_on DATE           NOT NULL,
    amount     DECIMAL(19, 2) NOT NULL
);
