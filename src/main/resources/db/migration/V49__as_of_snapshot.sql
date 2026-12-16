-- Statements as of a date. When a sheet's today moves on from a date, everything the sheet holds
-- is copied, as it stands at the end of that date, into a schema of its own (schema_name), with
-- the same tables and ids: a statement as of a date reads the latest copy taken from that date or
-- before it, with that date as the sheet's today. A later copy from the same date replaces it.
CREATE TABLE as_of_snapshot (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    snapshot_day DATE         NOT NULL,
    schema_name VARCHAR(100) NOT NULL UNIQUE
);
CREATE INDEX as_of_snapshot_sheet ON as_of_snapshot (sheet_id, snapshot_day, id);
CREATE SEQUENCE as_of_snapshot_seq START WITH 1;
