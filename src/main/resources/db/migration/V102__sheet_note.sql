-- The sheet's notes: a text, who added it and the sheet's today when it was added. Listed newest
-- first; as of a date, only those added while the sheet's today was on or before it.
CREATE TABLE sheet_note (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    text       VARCHAR(2000) NOT NULL,
    added_by   VARCHAR(200)  NOT NULL,
    added_on   DATE          NOT NULL
);
CREATE INDEX sheet_note_sheet ON sheet_note (sheet_id);
