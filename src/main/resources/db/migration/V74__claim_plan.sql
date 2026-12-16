-- A person's plans: an amount (0.00 or more, two decimals), a start date, every N days (N at least 1)
-- and an end date (not before the start). Generating makes a DRAFT claim for each plan date (the
-- start, then every N days) up to the end and the sheet's today that has none yet.
CREATE TABLE claim_plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    amount     DECIMAL(14, 2) NOT NULL CHECK (amount >= 0),
    start_date DATE           NOT NULL,
    every_days INT            NOT NULL CHECK (every_days >= 1),
    end_date   DATE           NOT NULL,
    CONSTRAINT claim_plan_dates CHECK (end_date >= start_date)
);
-- The plan dates a plan has made its claim for (each at most once), and the claim made.
CREATE TABLE claim_plan_made (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id   BIGINT       NOT NULL REFERENCES claim_plan (id) ON DELETE CASCADE,
    plan_date DATE         NOT NULL,
    claim_id  BIGINT       REFERENCES claim (id) ON DELETE SET NULL,
    PRIMARY KEY (plan_id, plan_date)
);
