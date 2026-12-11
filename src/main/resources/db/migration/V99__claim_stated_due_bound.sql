-- A statement now binds a claim's due as shown, late charge (and floor) included: while a claim is
-- stated it shows and totals stated_due as is, and its late charge no longer follows the sheet's
-- today, until the statement is cancelled.
COMMENT ON COLUMN claim.stated_due IS 'The due a statement bound the claim to, late charge included (NULL: n/a)';
