-- Claims are listed newest first by when they arrived under their person: a claim moved to another
-- person is listed as that person's newest claim, whatever its id or date. "listed" is the claim's
-- place in that order on its sheet (larger is newer); a new claim, or one just moved, takes the
-- sheet's next value.
ALTER TABLE claim ADD COLUMN listed BIGINT;
UPDATE claim SET listed = id;
ALTER TABLE claim ALTER COLUMN listed SET NOT NULL;
