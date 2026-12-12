-- A settled claim's due, fixed when it was settled: amount × the rate of its person's grade at that
-- moment, rounded half up to the cent. Later rate changes do not alter it. NULL for a claim that is
-- not settled, or that was settled while its grade had no rate (its due then stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(15, 2);
