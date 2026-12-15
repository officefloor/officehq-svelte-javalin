-- A person's plans: an amount, a start date, every N days (N at least 1) and an end date (never before
-- the start). The id keeps the order they were added in.
CREATE TABLE plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL REFERENCES person (id),
    amount     DECIMAL(19, 2) NOT NULL,
    start_date DATE           NOT NULL,
    every_days INT            NOT NULL CHECK (every_days >= 1),
    end_date   DATE           NOT NULL,
    CHECK (end_date >= start_date)
);
-- The claims a plan has made: one per plan date at most.
CREATE TABLE plan_claim (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id   BIGINT       NOT NULL REFERENCES plan (id),
    plan_date DATE         NOT NULL,
    claim_id  BIGINT       NOT NULL REFERENCES claim (id),
    PRIMARY KEY (plan_id, plan_date)
);
