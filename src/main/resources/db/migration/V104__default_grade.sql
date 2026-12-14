-- The sheet's default grade (A, B or C; null: blank, which means A), not dated: the grade the
-- quick-add bar gives a person it adds, and an import line with a blank grade adds a person with.
-- Changing it changes no one already on the sheet.
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);
