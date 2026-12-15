-- The sheet's rounding policy date (NULL: blank, the policy date is then the sheet's today). A
-- claim dated before it rounds its live figures (the rate step and the late charge) half up; one
-- dated on or after it rounds half to even. A correction rounds by the date of the claim it
-- corrects. Settled and statement-bound figures are not changed by it.
ALTER TABLE sheet ADD COLUMN policy_date DATE;
