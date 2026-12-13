-- The sheet's policy date (null: the sheet's today). A claim dated before it rounds half up; on or
-- after it, half to even.
ALTER TABLE sheet ADD COLUMN policy_date DATE;
