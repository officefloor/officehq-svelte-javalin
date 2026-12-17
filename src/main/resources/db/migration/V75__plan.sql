-- A person's plans: an amount every N days from a start date to an end date. Generating the plans
-- makes a DRAFT claim for each plan date reached that has none yet; plan_claim records, per plan,
-- the dates it has made a claim for (one each).
CREATE TABLE plan (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL REFERENCES person (id),
    amount     DECIMAL(14, 2) NOT NULL,
    start_date DATE           NOT NULL,
    every_days INT            NOT NULL CHECK (every_days >= 1),
    end_date   DATE           NOT NULL,
    CHECK (end_date >= start_date)
);
CREATE INDEX plan_sheet ON plan (sheet_id, id);

CREATE TABLE plan_claim (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id   BIGINT       NOT NULL REFERENCES plan (id),
    plan_date DATE         NOT NULL,
    claim_id  BIGINT       NOT NULL,
    PRIMARY KEY (plan_id, plan_date)
);
CREATE TRIGGER plan_undo AFTER INSERT, UPDATE, DELETE ON plan FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER plan_claim_undo AFTER INSERT, UPDATE, DELETE ON plan_claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
