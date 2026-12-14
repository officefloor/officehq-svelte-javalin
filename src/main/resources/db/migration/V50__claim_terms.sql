-- The terms a claim's due-by was fixed with, kept so a holiday added later can work its due-by out
-- again with the same terms. Existing claims take the terms that fix a claim of theirs now: the
-- person's own terms, else their grade's terms in force on the claim's date, else the sheet's terms
-- in force on that date (14 before every from-date).
ALTER TABLE claim ADD COLUMN terms INT;
UPDATE claim SET terms = COALESCE((SELECT p.terms FROM person p WHERE p.id = claim.person_id),
    (SELECT CAST(s.setting_value AS INT) FROM sheet_setting_dated s WHERE s.sheet_id = claim.sheet_id
        AND s.setting_key = 'terms-' || (SELECT g.grade FROM person_grade g WHERE g.person_id = claim.person_id
            AND (g.from_date IS NULL OR g.from_date <= claim.claim_date) ORDER BY g.from_date DESC NULLS LAST LIMIT 1)
        AND s.from_date <= claim.claim_date ORDER BY s.from_date DESC LIMIT 1),
    (SELECT CAST(s.setting_value AS INT) FROM sheet_setting_dated s WHERE s.sheet_id = claim.sheet_id
        AND s.setting_key = 'terms' AND s.from_date <= claim.claim_date ORDER BY s.from_date DESC LIMIT 1),
    14);
ALTER TABLE claim ALTER COLUMN terms SET NOT NULL;
