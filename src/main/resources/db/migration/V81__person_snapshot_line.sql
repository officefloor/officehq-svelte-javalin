-- A person's snapshot lines: one for each SNAPSHOT written for them when the sheet's today moved
-- on, with the day being left and the person's due-total as it stood then ("n/a" when unknown).
CREATE TABLE person_snapshot_line (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    person_id BIGINT      NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    left_day  DATE        NOT NULL,
    due       VARCHAR(32) NOT NULL
);
CREATE INDEX person_snapshot_line_person ON person_snapshot_line (person_id, id);
