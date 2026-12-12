-- A sheet: everything else in the app is kept per sheet. A row is created the first time an id is loaded.
CREATE TABLE sheet (
    id         VARCHAR(200) PRIMARY KEY,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);
