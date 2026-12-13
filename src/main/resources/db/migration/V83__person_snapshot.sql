-- One line per SNAPSHOT written for a person: the day being left and their due-total then (null: n/a).
CREATE TABLE person_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL,
    on_date DATE NOT NULL,
    due_total DECIMAL(14, 2)
);
CREATE INDEX person_snapshot_sheet ON person_snapshot (sheet_id, person_id, id);
