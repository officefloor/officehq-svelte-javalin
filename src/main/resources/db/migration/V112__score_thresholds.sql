-- The sheet's score thresholds, whole numbers (blank: none; no band shows while either is blank).
ALTER TABLE sheet ADD COLUMN score_mid INT;
ALTER TABLE sheet ADD COLUMN score_high INT;
