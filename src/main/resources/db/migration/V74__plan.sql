-- A person's plans: an amount every N days from a start date to an end date. Generating the
-- sheet's plans makes a DRAFT claim for each plan date (up to the end and the sheet's today) that
-- the plan has not made one for yet; plan_claim records the dates each plan has made a claim for.
CREATE TABLE plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    person_id  BIGINT        NOT NULL REFERENCES person (id),
    amount     DECIMAL(15, 2) NOT NULL,
    start_date DATE          NOT NULL,
    every_days INT           NOT NULL,
    end_date   DATE          NOT NULL
);
CREATE INDEX plan_sheet ON plan (sheet_id, id);

CREATE TABLE plan_claim (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id   BIGINT NOT NULL REFERENCES plan (id),
    plan_date DATE   NOT NULL,
    claim_id  BIGINT NOT NULL,
    CONSTRAINT plan_claim_date UNIQUE (plan_id, plan_date)
);

CREATE TRIGGER plan_history AFTER INSERT, UPDATE, DELETE ON plan FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
CREATE TRIGGER plan_claim_history AFTER INSERT, UPDATE, DELETE ON plan_claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
