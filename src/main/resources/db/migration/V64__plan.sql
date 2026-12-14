-- A person's plans: an amount (two decimals, 0.00 or more), a start date, every N days (N at least
-- 1) and an end date on or after the start. Listed in the order added. Generating makes a DRAFT
-- claim for each plan date (the start, then every N days) up to the end and the sheet's today that
-- has none yet; plan_claim keeps which plan date made which claim.
CREATE TABLE plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL,
    amount     DECIMAL(19, 2) NOT NULL,
    start_date DATE           NOT NULL,
    every_days INT            NOT NULL CHECK (every_days >= 1),
    end_date   DATE           NOT NULL,
    CHECK (end_date >= start_date)
);
CREATE INDEX plan_sheet ON plan (sheet_id);

CREATE TABLE plan_claim (
    plan_id   BIGINT       NOT NULL REFERENCES plan (id),
    plan_date DATE         NOT NULL,
    sheet_id  VARCHAR(200) NOT NULL,
    claim_id  BIGINT       NOT NULL,
    PRIMARY KEY (plan_id, plan_date)
);
