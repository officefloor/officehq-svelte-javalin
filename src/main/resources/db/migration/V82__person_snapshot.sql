-- A person's snapshot lines: one per SNAPSHOT written for them when the sheet's today changes,
-- with the day being left and their due-total as it stood then (null: n/a).
CREATE TABLE person_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    left_day  DATE         NOT NULL,
    due_total DECIMAL(19, 2)
);
CREATE INDEX person_snapshot_person ON person_snapshot (sheet_id, person_id);
