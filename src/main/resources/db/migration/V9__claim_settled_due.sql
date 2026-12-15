-- A settled claim's due, fixed when it was settled: its amount times its person's grade rate at
-- that moment. Later rate changes do not alter it. NULL for a claim that is not settled, or that
-- was settled when its grade had no rate (its due then stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(14, 2);
