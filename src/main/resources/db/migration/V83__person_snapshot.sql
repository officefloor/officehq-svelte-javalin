-- A SNAPSHOT written for a person when the sheet's today moved: the day being left and the person's
-- due-total as it stood then (two decimals, or "n/a" when they had none), in the order written.
CREATE TABLE person_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    snap_day  DATE         NOT NULL,
    due_total VARCHAR(40)  NOT NULL
);
CREATE INDEX person_snapshot_person ON person_snapshot (sheet_id, person_id, id);
