-- A sheet: everything else in the app is kept per sheet. A sheet row is created the first time
-- its id is loaded; until then the sheet is empty.
CREATE TABLE sheet (
    id         VARCHAR(200) PRIMARY KEY,
    created_by VARCHAR(200) NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
