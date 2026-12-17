-- The sheet's fiscal year start month: 1 to 12 (NULL means 1, January), not dated. A fiscal year is
-- named FY<yyyy> by the calendar year its first day falls in.
ALTER TABLE sheet ADD COLUMN fiscal_start_month INT;
