-- The most OPEN or PENDING claims a person may have in the period at once (null: no cap). Opening a
-- claim that belongs to the period is refused when its person already has that many there.
ALTER TABLE period ADD COLUMN claim_cap INT;
