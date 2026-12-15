-- A steward may set a claim's due-by directly; a due-by set so stays as set, and a holiday added
-- later does not move it.
ALTER TABLE claim ADD COLUMN due_by_set BOOLEAN DEFAULT FALSE NOT NULL;
