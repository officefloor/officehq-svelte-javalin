-- A statement now binds a claim's due as shown: stated_due holds the figure with its late charge
-- (and the floor) included, so while bound the claim's late charge no longer follows the sheet's
-- today. The next statement keeps a bound figure as it is; cancelling the statement unbinds it.
COMMENT ON COLUMN claim.stated_due IS 'the due as shown when the last statement bound it, late charge and floor included';
