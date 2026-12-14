-- A claim's due-by set directly by a steward stays as set: a holiday added later does not re-fix it.
ALTER TABLE claim ADD COLUMN due_by_set BOOLEAN DEFAULT FALSE NOT NULL;
