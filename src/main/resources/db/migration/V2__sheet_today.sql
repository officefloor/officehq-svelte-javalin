-- The sheet's own "today": every date decision and default date on the sheet uses it, never the
-- real clock. NULL means it has not been set, and the sheet's today is the real date.
ALTER TABLE sheet ADD COLUMN today DATE;
