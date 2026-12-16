-- The sheet's score log switch (on or blank; not dated). While it is on, a change of the sheet's
-- today writes a SCORE line per person (in list order) of their score on the day being left.
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN DEFAULT FALSE NOT NULL;
