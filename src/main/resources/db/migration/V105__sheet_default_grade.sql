-- The sheet's default grade (A, B or C; NULL: blank, which means A; not dated). The quick-add bar
-- gives a new person this grade, and an import line with a blank grade uses it.
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);
