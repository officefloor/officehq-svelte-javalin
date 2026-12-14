-- A claim's due-by is fixed when the claim is created: its date plus the terms of its person's grade
-- in force on that date (terms-<grade>, or the sheet's terms when the grade has none). Later changes
-- to the terms or to the claim's date do not alter it. Existing claims take their date plus the
-- sheet's terms as they stand (14 when unset).
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim SET due_by = DATEADD('DAY', COALESCE((SELECT CAST(s.setting_value AS INT) FROM sheet_setting s
    WHERE s.sheet_id = claim.sheet_id AND s.setting_key = 'terms'), 14), claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
