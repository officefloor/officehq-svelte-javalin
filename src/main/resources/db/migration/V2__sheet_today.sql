-- Each sheet has its own "today": every date decision and default date uses it, never the real clock.
-- It starts as the real date on the day the sheet is first loaded.
ALTER TABLE sheet ADD COLUMN today DATE NOT NULL DEFAULT CURRENT_DATE;
