-- Opening balances: an amount pasted for a person and a period is added to their opening figure for
-- it, which adds to their carried figure for the period. While the period is open the carried figure
-- (live) includes it; closing the period fixes the carried figure with it included, and an opening
-- pasted for a closed period is stored but leaves the fixed figure alone until it is reopened.
CREATE TABLE period_person_opening (
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    period_id BIGINT         NOT NULL REFERENCES period (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    amount    DECIMAL(16, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
CREATE INDEX period_person_opening_sheet ON period_person_opening (sheet_id);
CREATE TRIGGER period_person_opening_undo AFTER INSERT, UPDATE, DELETE ON period_person_opening FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
