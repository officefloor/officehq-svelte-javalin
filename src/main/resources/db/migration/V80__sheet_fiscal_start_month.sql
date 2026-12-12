-- The sheet's fiscal year start month: 1 to 12 (1 unless set). A fiscal year is named FY<yyyy> by the
-- calendar year its first day falls in. Not dated.
ALTER TABLE sheet ADD COLUMN fiscal_start_month INT DEFAULT 1 NOT NULL;
