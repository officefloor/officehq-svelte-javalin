-- A statement taken for a person: their due-total at that moment (NULL: n/a), how many of their
-- claims counted, and the sheet's today when it was taken. A person's statements are in the order
-- taken (by id); the last one is their latest.
CREATE TABLE statement (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL REFERENCES person (id),
    due_total  DECIMAL(19, 2),
    claims     INT            NOT NULL,
    taken_on   DATE           NOT NULL,
    taken_by   VARCHAR(255)   NOT NULL
);
CREATE INDEX statement_person ON statement (sheet_id, person_id, id);
-- A claim bound by its person's latest statement: it shows and totals stated_due (NULL: n/a)
-- instead of its live figure, until the next statement rebinds or unbinds it.
ALTER TABLE claim ADD COLUMN stated BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(19, 2);
