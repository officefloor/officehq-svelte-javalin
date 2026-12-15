-- The sheet's score log switch: while on, changing the sheet's today audits a SCORE line per person.
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN DEFAULT FALSE NOT NULL;
