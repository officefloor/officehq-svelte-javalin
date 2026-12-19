-- A person's snapshot lines: one per SNAPSHOT written for them when the sheet's today changes,
-- with the day being left and their due-total on it (two decimals or n/a), oldest first by id.
CREATE TABLE person_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    snapshot_date DATE NOT NULL,
    due_total VARCHAR(20) NOT NULL
);
CREATE INDEX person_snapshot_sheet ON person_snapshot (sheet_id, person_id, id);
