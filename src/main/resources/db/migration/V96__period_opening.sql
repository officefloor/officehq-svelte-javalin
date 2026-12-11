-- Opening balances: an amount (0.00 or more) added to a person's carried figure for a period of
-- their sheet. Each pasted line adds a row; a person's opening for a period is the sum of their rows.
-- A closed or soft-closed period keeps the carried figure fixed when it was closed.
CREATE TABLE period_opening (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    period_id BIGINT         NOT NULL REFERENCES period (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    amount    DECIMAL(19, 2) NOT NULL,
    CHECK (amount >= 0)
);
CREATE INDEX period_opening_sheet ON period_opening (sheet_id, period_id, person_id);
CREATE TRIGGER period_opening_history AFTER INSERT, UPDATE, DELETE ON period_opening FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
