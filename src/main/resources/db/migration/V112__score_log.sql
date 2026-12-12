-- The sheet's score log switch: on (TRUE) or blank (FALSE, the start). Not dated. While it is on,
-- changing the sheet's today writes a SCORE line per person (list order), before the SNAPSHOT lines.
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN DEFAULT FALSE NOT NULL;
