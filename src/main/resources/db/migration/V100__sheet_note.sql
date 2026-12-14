-- The sheet's notes: each with the sheet's today when it was added and the user who added it;
-- seq keeps the order they were added (listed newest first).
CREATE TABLE sheet_note (
    sheet_id VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    seq      BIGINT        AUTO_INCREMENT PRIMARY KEY,
    added_on DATE          NOT NULL,
    added_by VARCHAR(200)  NOT NULL,
    text     VARCHAR(4000) NOT NULL
);
