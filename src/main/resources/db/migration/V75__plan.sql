-- A person's plans: an amount (two decimals, not below zero), a start date, every N days (a whole
-- number, at least 1) and an end date (not before the start). Generating makes a DRAFT claim for each
-- plan date (the start, then every N days) up to the end and the sheet's today; plan_made keeps the
-- dates a plan has made a claim for, so a date is made once only.
CREATE TABLE plan (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    amount DECIMAL(19, 2) NOT NULL CHECK (amount >= 0),
    start_date DATE NOT NULL,
    every_days INT NOT NULL CHECK (every_days >= 1),
    end_date DATE NOT NULL,
    CHECK (end_date >= start_date)
);
CREATE TABLE plan_made (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id BIGINT NOT NULL REFERENCES plan (id),
    made_date DATE NOT NULL,
    PRIMARY KEY (plan_id, made_date)
);
