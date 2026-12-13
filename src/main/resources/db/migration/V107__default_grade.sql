-- The sheet's default grade (not dated): the grade a person added by the quick-add bar, or by an
-- import line with a blank grade, is given. Blank (null) means A.
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);
