-- A settled claim's due, fixed when it was settled: its amount times its person's grade rate at that
-- moment, divided by 100, rounded half up to cents. Null while the claim is not settled, and null
-- for a claim settled when its grade had no rate (its due then stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(14, 2);
