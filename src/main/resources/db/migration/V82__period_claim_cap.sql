-- A period may cap the open claims per person: a whole number of at least 1, NULL when blank (none).
-- Opening a claim whose due-by is inside the period is refused while its person already has that
-- many OPEN or PENDING claims whose due-by is inside it.
ALTER TABLE period ADD COLUMN claim_cap INT CHECK (claim_cap IS NULL OR claim_cap >= 1);
