-- A person's statements: each records the person's due-total at that moment ('n/a' when they had
-- none) and the sheet's today when it was taken. Listed by id; the last one is the latest.
CREATE TABLE statement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    taken_on  DATE         NOT NULL,
    due_total VARCHAR(20)  NOT NULL,
    taken_by  VARCHAR(200) NOT NULL
);
CREATE INDEX statement_person ON statement (sheet_id, person_id, id);
-- A claim that counted at its person's last statement is bound (stated) to the figure it had then
-- (stated_due; NULL when it had no figure, so it stays live). Later rate or grade changes do not
-- alter it; the next statement rebinds the person's counting claims and unbinds the others.
ALTER TABLE claim ADD COLUMN stated BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(14, 2);
