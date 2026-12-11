-- A person's snapshots: one per SNAPSHOT written for them when the sheet's today changed, holding
-- the day being left and their due-total then (NULL for n/a). Kept apart from the figures: no
-- reference to the person, so it outlives a history restore of the sheet's people.
CREATE TABLE person_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(255)   NOT NULL,
    person_id BIGINT         NOT NULL,
    taken_for DATE           NOT NULL,
    due_total DECIMAL(19, 2)
);
CREATE INDEX person_snapshot_person ON person_snapshot (person_id, id);
