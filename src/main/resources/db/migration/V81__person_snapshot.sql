-- A person's snapshot lines: one per SNAPSHOT written for them when the sheet's today moved on,
-- the day being left and their due-total on it (two decimals, or n/a). Shown oldest first.
CREATE TABLE person_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    left_date DATE         NOT NULL,
    due_total VARCHAR(20)  NOT NULL
);
CREATE INDEX person_snapshot_person ON person_snapshot (sheet_id, person_id, id);
