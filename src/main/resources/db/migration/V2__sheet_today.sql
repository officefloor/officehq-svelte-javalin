-- The sheet's own "today": every date decision and default date in the sheet uses it, never the
-- real clock. A new sheet starts at the real date.
ALTER TABLE sheet ADD COLUMN today DATE DEFAULT CURRENT_DATE NOT NULL;
