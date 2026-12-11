-- A settled claim's due, fixed when it was settled: its amount at its person's grade's rate then,
-- rounded half up to cents. NULL for a claim that is not settled, or settled while its grade had no rate.
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(19, 2);
