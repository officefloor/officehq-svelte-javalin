-- A claim's external reference (null: none). Unique per sheet without regard to case, checked by
-- the server.
ALTER TABLE claim ADD COLUMN ext_ref VARCHAR(200);
