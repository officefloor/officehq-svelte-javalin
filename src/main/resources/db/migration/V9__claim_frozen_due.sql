-- A settled claim's due, fixed at the moment it was settled: its amount times its person's grade's
-- rate then, rounded half up to the cent. Later rate or grade changes do not alter it. Null while
-- the claim is not settled, or when its grade had no rate at settling; then the due stays live.
ALTER TABLE claim ADD COLUMN due DECIMAL(19, 2);
