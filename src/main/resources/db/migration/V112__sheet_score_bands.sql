-- The sheet's score thresholds: whole numbers; while both are set each person shows a band (HIGH at
-- or above score_high, MID at or above score_mid, else LOW). NULL for none. Not dated.
ALTER TABLE sheet ADD COLUMN score_mid INT;
ALTER TABLE sheet ADD COLUMN score_high INT;
