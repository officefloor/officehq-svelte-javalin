-- A sheet's state as it stood at the end of a today: when the sheet's today changes away from a
-- date, every row of the sheet (in each of its tables) is copied into a schema of its own
-- (schema_name), and as_of records the date it was the sheet's today. A statement taken as of a
-- date before the sheet's today is worked out against the latest-taken copy whose as_of is on or
-- before that date (every change made while the sheet's today was on or before it). A new copy
-- supersedes, and drops, the sheet's earlier copies whose as_of is on or after its own.
CREATE TABLE sheet_snapshot (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    as_of       DATE         NOT NULL,
    schema_name VARCHAR(100)
);
CREATE INDEX sheet_snapshot_sheet ON sheet_snapshot (sheet_id, id);
-- A statement's taken_on is its statement date: the sheet's today when it was taken, or the date
-- it was taken as of.
