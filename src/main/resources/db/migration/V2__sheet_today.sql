-- The sheet's own "today": every date-dependent decision and default date in the app uses it,
-- never the real clock. A new sheet starts at the real date (set when the sheet is created).
ALTER TABLE sheet ADD COLUMN today DATE;
