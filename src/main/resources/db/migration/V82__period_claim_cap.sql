-- A period's cap on open claims per person (a whole number of at least 1; NULL: none). Opening a
-- claim whose due-by is inside the period is refused while its person already has that many OPEN
-- or PENDING claims there.
ALTER TABLE period ADD COLUMN claim_cap INT;
