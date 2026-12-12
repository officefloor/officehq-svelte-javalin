-- The sheet's score thresholds: whole numbers, or NULL (blank). Not dated. While both are set, each
-- person shows a band: HIGH at or above score_high, MID at or above score_mid, else LOW.
ALTER TABLE sheet ADD COLUMN score_mid INT NULL;
ALTER TABLE sheet ADD COLUMN score_high INT NULL;
