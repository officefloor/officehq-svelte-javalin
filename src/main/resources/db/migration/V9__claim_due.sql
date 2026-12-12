-- A settled claim's due, fixed at the moment of settling (amount × its person's grade rate, rounded
-- half up to cents); later rate changes do not alter it. NULL for a claim that is not settled, or
-- one settled while its grade had no rate: such a claim's due stays live.
ALTER TABLE claim ADD COLUMN due DECIMAL(14, 2);
