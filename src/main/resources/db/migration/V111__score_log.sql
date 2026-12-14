-- Score log switch (not dated; FALSE: blank). While on, changing the sheet's today writes one SCORE
-- line per person, in list order, with the score as it stood on the day being left.
ALTER TABLE sheet ADD COLUMN score_log BOOLEAN DEFAULT FALSE NOT NULL;
