-- A claim's stated_due is now the due it showed when its person's statement bound it, late charge and
-- floor included (before, it was the rate figure, with the late charge following the sheet's today).
COMMENT ON COLUMN claim.stated_due IS 'the due as shown when bound by a statement, late charge and floor included';
