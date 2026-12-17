-- A sheet's notes: a text, who added it and the sheet's today when it was added. Listed newest first.
CREATE TABLE sheet_note (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    note_text  VARCHAR(4000) NOT NULL,
    added_on   DATE          NOT NULL,
    by_user    VARCHAR(255)  NOT NULL
);
