-- A person's plans: an amount, a start date, every N days (at least 1) and an end date. Generating
-- makes a DRAFT claim for each plan date (the start, then every N days) up to the end and the
-- sheet's today; plan_claim records which plan dates have their claim, so each is made once.
CREATE TABLE plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL,
    person_id  BIGINT NOT NULL,
    amount     DECIMAL(14, 2) NOT NULL,
    start_date DATE NOT NULL,
    every_days INT NOT NULL,
    end_date   DATE NOT NULL
);

CREATE TABLE plan_claim (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    plan_id   BIGINT NOT NULL,
    plan_date DATE NOT NULL,
    claim_id  BIGINT NOT NULL,
    UNIQUE (plan_id, plan_date)
);
