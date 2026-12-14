-- The statements a transferred person left behind on the sheet they came from, kept (as they were)
-- so an undo of that transfer gives them back. Only the person's last transfer is kept.
CREATE TABLE transfer_left_statement (
    id         BIGINT       PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL,
    person_id  BIGINT       NOT NULL,
    taken_on   DATE         NOT NULL,
    due_total  VARCHAR(20)  NOT NULL,
    taken_by   VARCHAR(200) NOT NULL,
    list_order BIGINT
);
CREATE INDEX transfer_left_statement_person ON transfer_left_statement (person_id);
