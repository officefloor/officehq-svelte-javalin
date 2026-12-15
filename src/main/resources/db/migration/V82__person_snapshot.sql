-- A person's snapshot lines: one per SNAPSHOT audited for them, when the sheet's today changes, with the
-- day being left and their due-total as it stood then (NULL when it was n/a).
CREATE TABLE person_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT NOT NULL REFERENCES person(id) ON DELETE CASCADE,
    snapshot_day DATE NOT NULL,
    due_total DECIMAL(19, 2)
);
CREATE INDEX person_snapshot_person ON person_snapshot(person_id);
