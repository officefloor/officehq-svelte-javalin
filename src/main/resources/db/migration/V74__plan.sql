-- A person's plans: an amount, a start date, every N days and an end date. Generating makes a
-- DRAFT claim for each plan date (the start, then every N days) up to the end and the sheet's
-- today that the plan has not made one for yet; plan_claim records the dates a plan has made.
CREATE TABLE plan (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id   BIGINT         NOT NULL,
    amount      DECIMAL(19, 2) NOT NULL,
    start_date  DATE           NOT NULL,
    every_days  INT            NOT NULL,
    end_date    DATE           NOT NULL,
    by_user     VARCHAR(255)   NOT NULL
);
CREATE INDEX plan_sheet ON plan (sheet_id, id);

CREATE TABLE plan_claim (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT       NOT NULL REFERENCES plan (id),
    claim_date DATE         NOT NULL,
    claim_id   BIGINT       NOT NULL,
    CONSTRAINT plan_claim_date UNIQUE (plan_id, claim_date)
);
