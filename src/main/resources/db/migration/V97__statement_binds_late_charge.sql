-- A statement now binds a claim's due as shown, late charge (and floor) included: while bound
-- (stated), the claim shows and totals stated_due as it is, and its late charge no longer follows
-- the sheet's today. The next statement binds the figure as shown then; cancelling the statement
-- makes the claim live again. A settled claim's frozen settled_due still comes first.
COMMENT ON COLUMN claim.stated_due IS 'The due as shown when the last statement bound the claim, late charge included (NULL: n/a)';
