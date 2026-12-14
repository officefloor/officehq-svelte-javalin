-- A statement now binds a claim's due as shown, late charge included: stated_due holds that due and,
-- while the claim is bound, it shows and totals that figure (no floor or late charge added on top,
-- so the late charge no longer follows the sheet's today). A settled claim's settled_due still wins.
COMMENT ON COLUMN claim.stated_due IS 'The due a statement bound the claim to, late charge included (null: n/a)';
