-- A period may cap the number of open claims per person: a whole number of at least 1, or NULL for
-- none. Opening a claim that belongs to the period (its due-by is inside it), alone or in a bulk
-- open, is refused while its person already has that many OPEN or PENDING claims in the period.
ALTER TABLE period ADD COLUMN claim_cap INT;
