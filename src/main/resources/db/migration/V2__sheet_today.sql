-- A sheet's "today": the date every date-dependent decision and default on the sheet uses.
-- It starts as the real date when the sheet is first loaded, and can be changed on screen.
ALTER TABLE sheet ADD COLUMN today DATE;
UPDATE sheet SET today = CAST(created_at AS DATE) WHERE today IS NULL;
ALTER TABLE sheet ALTER COLUMN today SET NOT NULL;
