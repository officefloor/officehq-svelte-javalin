-- The sheet's default grade (one of the grades; NULL is blank: A; not dated): the grade the
-- quick-add bar gives a new person, and the grade of an import line whose grade is blank.
-- Changing it changes no one.
ALTER TABLE sheet ADD COLUMN default_grade VARCHAR(1);
