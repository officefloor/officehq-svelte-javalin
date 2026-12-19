-- The sheet's score log switch: while on, changing the sheet's today writes a SCORE line per person
-- (their score on the day being left) ahead of the SNAPSHOT lines. Off (FALSE) when blank. Not dated.
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN DEFAULT FALSE NOT NULL;
