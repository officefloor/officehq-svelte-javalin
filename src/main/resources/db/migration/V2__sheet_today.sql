-- Each sheet's own "today": every date decision and default date in the app uses it, never the
-- real clock. A new sheet starts at the real date it was first loaded on.
ALTER TABLE sheet ADD COLUMN today DATE;
UPDATE sheet SET today = CAST(created_at AS DATE) WHERE today IS NULL;
ALTER TABLE sheet ALTER COLUMN today SET NOT NULL;
