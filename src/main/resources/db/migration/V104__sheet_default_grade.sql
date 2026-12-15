-- The sheet's default grade (undated; null: A): the grade the quick-add bar gives a new person, and the
-- grade of an import line whose grade is blank. Changing it changes no one already on the sheet.
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);
