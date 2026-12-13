-- A person's plans: an amount (more than 0.00, two decimals) from a start date every N days (N at
-- least 1) up to an end date (on or after the start). id keeps the order they were added.
CREATE TABLE plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL,
    amount     DECIMAL(19, 2) NOT NULL,
    start_date DATE           NOT NULL,
    every_days INT            NOT NULL,
    end_date   DATE           NOT NULL
);
-- The claims a plan has made: one per plan date at most.
CREATE TABLE plan_claim (
    sheet_id  VARCHAR(200) NOT NULL,
    plan_id   BIGINT       NOT NULL REFERENCES plan (id),
    plan_date DATE         NOT NULL,
    claim_id  BIGINT       NOT NULL,
    PRIMARY KEY (plan_id, plan_date)
);
