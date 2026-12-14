-- A person's snapshot lines: one per SNAPSHOT written for them when the sheet's today changed, the
-- day being left and their due-total as it stood on it (two decimals or n/a). Oldest first by id.
CREATE TABLE person_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT      NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    sheet_id  VARCHAR(255) NOT NULL,
    snapshot_day DATE      NOT NULL,
    due_total VARCHAR(32) NOT NULL
);
