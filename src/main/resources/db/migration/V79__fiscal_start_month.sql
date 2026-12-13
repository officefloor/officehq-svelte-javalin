-- The sheet's fiscal year start month (1 to 12; 1 unless set, not dated). A fiscal year is named
-- FY<yyyy> by the calendar year its first day falls in.
ALTER TABLE sheet ADD COLUMN fiscal_start_month INT NOT NULL DEFAULT 1;
