-- The history an as-of view reads: every row a sheet holds, in every table that belongs to it, as it
-- stood after each change, stamped with the sheet's today when the change was made (made_on). The
-- row as of a date is the last record (by id) of its key made on or before that date; a record with
-- no data marks the row removed. A record is written only when the row moved since its last one (see
-- AsOf). The store is built from empty on every start, so nothing older needs carrying over.
CREATE TABLE row_history (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)     NOT NULL,
    tbl       VARCHAR(100)     NOT NULL,
    row_key   VARCHAR(2000)    NOT NULL,
    made_on   DATE             NOT NULL,
    data      CHARACTER LARGE OBJECT
);
CREATE INDEX row_history_row ON row_history (sheet_id, tbl, row_key, id);
CREATE INDEX row_history_day ON row_history (sheet_id, made_on, id);
