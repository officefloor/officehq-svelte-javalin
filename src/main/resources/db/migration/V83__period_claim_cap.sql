-- A period may cap how many OPEN or PENDING claims each person has in it (a claim is in the period
-- containing its due-by); null for no cap. Opening a claim that would pass the cap is refused.
ALTER TABLE period ADD COLUMN claim_cap INT;
