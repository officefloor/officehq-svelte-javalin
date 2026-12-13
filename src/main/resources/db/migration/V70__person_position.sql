-- A person's position in the sheet's list (lower first); people already there keep the order they were added.
ALTER TABLE person ADD COLUMN list_pos BIGINT;
UPDATE person p SET list_pos = (SELECT COUNT(*) FROM person q WHERE q.sheet_id = p.sheet_id AND q.id <= p.id);
ALTER TABLE person ALTER COLUMN list_pos SET NOT NULL;
CREATE INDEX person_sheet_pos ON person (sheet_id, list_pos);
