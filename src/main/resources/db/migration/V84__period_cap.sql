-- A period may cap the number of OPEN or PENDING claims each person has in it (a whole number of at
-- least 1); NULL for none.
ALTER TABLE period ADD COLUMN claim_cap INT;
