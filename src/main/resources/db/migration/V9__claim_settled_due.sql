-- The due a claim had when it was settled (amount x its person's grade rate / 100, rounded half up),
-- kept so later rate changes do not alter it. Null for a claim not settled, or settled with no rate
-- to work from (its due then stays live).
ALTER TABLE claim ADD COLUMN settled_due DECIMAL(14, 2);
