-- A person's snapshots: when the sheet's today changes, each person's due-total on the day being left
-- (the day, and the due-total as written in the SNAPSHOT line: an amount, or n/a). Shown oldest first.
CREATE TABLE person_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    person_id BIGINT       NOT NULL REFERENCES person (id),
    snapshot_day DATE       NOT NULL,
    due_total VARCHAR(40)  NOT NULL
);
CREATE INDEX person_snapshot_person ON person_snapshot (person_id, id);
CREATE TRIGGER person_snapshot_undo AFTER INSERT, UPDATE, DELETE ON person_snapshot FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
