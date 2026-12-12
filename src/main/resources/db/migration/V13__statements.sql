-- A person's statements: each records the person's due-total when it was taken (NULL: n/a), how many
-- of their claims counted then, and the sheet's today at that moment.
CREATE TABLE statement (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    due_total DECIMAL(15, 2),
    claims    INT            NOT NULL,
    taken_on  DATE           NOT NULL
);
CREATE INDEX statement_person ON statement (sheet_id, person_id, id);

-- A claim bound by its person's last statement: it shows and totals stated_due (the figure it had
-- then; NULL when it had none) until the person's next statement rebinds or unbinds it.
ALTER TABLE claim ADD COLUMN stated BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(15, 2);
