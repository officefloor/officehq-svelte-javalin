-- A statement taken for a person: their due-total at that moment (null when it was n/a), how many of
-- their claims counted, the sheet's today when it was taken and who took it. Listed by id.
CREATE TABLE statement (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    due_total DECIMAL(15, 2),
    claim_count INT NOT NULL,
    statement_date DATE NOT NULL,
    taken_by VARCHAR(200) NOT NULL
);
CREATE INDEX statement_person ON statement (sheet_id, person_id, id);
-- A claim bound by its person's last statement: stated is true while it is bound, and stated_due is
-- the figure it had then (null when it had none: n/a). The claim shows and totals that figure until
-- its person's next statement rebinds it (when it counts) or unbinds it (when it does not).
ALTER TABLE claim ADD COLUMN stated BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(15, 2);
