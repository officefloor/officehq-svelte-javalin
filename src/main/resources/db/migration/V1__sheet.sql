-- A sheet: everything else in the app is kept per sheet. A row is created the first time an id
-- is loaded, so a sheet that was never loaded before starts empty.
CREATE TABLE sheet (
    id         VARCHAR(200) PRIMARY KEY,
    created_by VARCHAR(200) NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
