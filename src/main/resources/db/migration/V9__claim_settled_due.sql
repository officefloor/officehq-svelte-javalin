-- Settling a claim fixes its due: the amount times its person's grade's rate / 100 at that moment,
-- rounded half up to two decimals. Later rate (or grade) changes do not alter it. NULL for a claim
-- that is not settled, or that was settled while its grade had no rate (it had no figure to fix, so its due stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(14, 2);
