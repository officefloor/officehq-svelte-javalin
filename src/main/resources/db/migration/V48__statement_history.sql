-- Each statement taken for a person, numbered 1, 2, ... in the order taken (seq matches the person's
-- statement_count when it was taken), with its due-total (null: n/a) and date. Cancelling the last
-- statement deletes its row and puts the person's stated_total and statement_date back to the row
-- before it (none: null). Statements taken before this table existed have no row.
CREATE TABLE statement (
    person_id      BIGINT       NOT NULL REFERENCES person (id),
    sheet_id       VARCHAR(200) NOT NULL REFERENCES sheet (id),
    seq            INT          NOT NULL,
    stated_total   DECIMAL(14, 2),
    statement_date DATE         NOT NULL,
    PRIMARY KEY (person_id, seq)
);
