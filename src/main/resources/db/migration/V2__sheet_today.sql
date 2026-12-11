-- The sheet's "today": the date every date-dependent decision and default on the sheet uses,
-- in place of the real clock. It starts as the real date when the sheet is first loaded.
ALTER TABLE sheet ADD COLUMN today DATE NOT NULL DEFAULT CURRENT_DATE;
