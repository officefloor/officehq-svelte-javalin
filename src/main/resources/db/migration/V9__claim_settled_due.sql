-- A claim's due fixed when it is settled: its amount times its person's grade's rate at that moment,
-- divided by 100, rounded half up to the cent. Later rate or grade changes do not alter it. Null
-- while the claim is not settled, or when it was settled with no rate (its due then stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(15, 2);
