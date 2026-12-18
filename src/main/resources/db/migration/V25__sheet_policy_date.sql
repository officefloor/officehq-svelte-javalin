-- A sheet's policy date: a claim dated before it rounds half up, one dated on or after it half to
-- even (a correction by the date of the claim it corrects). None (null) means the sheet's today.
ALTER TABLE sheet ADD COLUMN policy_date DATE;
