-- A plan's amount changes, in the order made: changed on the sheet's today to a new amount. The
-- plan's amount is the latest one; claims generated before a change keep the amount they were made with.
CREATE TABLE plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id    BIGINT         NOT NULL REFERENCES plan (id),
    changed_on DATE           NOT NULL,
    amount     DECIMAL(15, 2) NOT NULL
);
CREATE INDEX plan_change_plan ON plan_change (plan_id, id);

CREATE TRIGGER plan_change_history AFTER INSERT, UPDATE, DELETE ON plan_change FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
