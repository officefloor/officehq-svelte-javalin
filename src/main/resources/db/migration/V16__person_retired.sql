-- A person can be retired from a date (retired_from; null while not retired). A person with a
-- retirement date counts as retired at once, whatever the date. No claim dated after it can be
-- added or have its date edited to after it; ClaimController and QuickAddController refuse those.
ALTER TABLE person ADD COLUMN retired_from DATE;
