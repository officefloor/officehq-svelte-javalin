-- What a sheet stored when its today moved: the rows that decide its figures (the sheet's own
-- settings, people, their grades and holds, claims and their logs, rates, dated settings, grade
-- terms and periods) as they stood at the end of was_today, kept when the sheet's today moved from
-- was_today to new_today. A statement taken as of a date reads the sheet as it stood at the end of
-- that date from here. data is the rows by table, serialized by the server.
CREATE TABLE sheet_snapshot (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    was_today DATE         NOT NULL,
    new_today DATE         NOT NULL,
    data      BLOB         NOT NULL
);
CREATE INDEX sheet_snapshot_sheet ON sheet_snapshot (sheet_id, id);
