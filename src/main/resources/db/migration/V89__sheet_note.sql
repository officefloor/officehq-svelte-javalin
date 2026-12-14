-- The sheet's notes: a text added by a user, kept with the sheet's today when it was added. Listed
-- newest first; shown as of a date, only the notes added while the sheet's today was on or before it.
CREATE TABLE sheet_note (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    added_on DATE          NOT NULL,
    added_by VARCHAR(200)  NOT NULL,
    text     VARCHAR(2000) NOT NULL
);
CREATE INDEX sheet_note_sheet ON sheet_note (sheet_id, id);
