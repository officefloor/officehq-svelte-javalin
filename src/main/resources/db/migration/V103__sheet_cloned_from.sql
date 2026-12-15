-- The sheet a clone was copied from (null: not a clone). A grade with no rate in force on a date on the sheet
-- nor on its parents takes the source's rate, then that of the source's parents and its own source, and so on.
ALTER TABLE sheet ADD COLUMN cloned_from VARCHAR(200);
