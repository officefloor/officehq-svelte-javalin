-- A claim's external reference: a text unique on its sheet without regard to case. NULL: none.
ALTER TABLE claim ADD COLUMN ref VARCHAR(200);
