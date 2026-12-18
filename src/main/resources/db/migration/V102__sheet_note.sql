-- The sheet's notes: a text, the user who added it and the sheet's today when it was added. A read
-- as of a date undoes the notes added while the sheet's today was after it (undo trigger).
CREATE TABLE sheet_note (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    added_on  DATE          NOT NULL,
    added_by  VARCHAR(200)  NOT NULL,
    text      VARCHAR(2000) NOT NULL
);
CREATE INDEX sheet_note_sheet ON sheet_note (sheet_id, id);
CREATE TRIGGER sheet_note_undo AFTER INSERT, UPDATE, DELETE ON sheet_note FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
