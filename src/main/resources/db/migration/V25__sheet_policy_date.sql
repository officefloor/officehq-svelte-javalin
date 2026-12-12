-- The sheet's rounding policy date (NULL: blank, the sheet's today). A claim dated before it rounds
-- its live figures half up; one dated on or after it rounds them half to even. A correction rounds
-- by the date of the claim it corrects.
ALTER TABLE sheet ADD COLUMN policy_date DATE;
