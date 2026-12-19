-- A sheet's fiscal year start month, 1 to 12 (1: the fiscal year is the calendar year). A fiscal
-- year is named FY<yyyy> by the calendar year its first day falls in. Not dated.
ALTER TABLE sheet ADD COLUMN fiscal_start_month INT NOT NULL DEFAULT 1;
