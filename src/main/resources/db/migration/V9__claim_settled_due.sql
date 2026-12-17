-- The due a claim had when it was settled: its amount at its person's grade's rate at that moment,
-- rounded half up to cents. Later rate or grade changes do not alter it. Empty for a claim that is
-- not settled, or that was settled while its person's grade had no rate (its due then stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(14, 2);
