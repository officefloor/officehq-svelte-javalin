-- A period may cap the number of OPEN or PENDING claims a person has in it (claims whose due-by it
-- contains): a whole number of at least 1, or NULL for no cap.
ALTER TABLE period ADD COLUMN claim_cap INT;
