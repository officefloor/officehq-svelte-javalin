-- The floor is applied before the late charge again: a claim's live due is its rate figure raised to the
-- floor, plus the late charge worked out on that floored figure. A statement binds that due (the floored
-- figure with its late charge); a settled claim's settled_due stays frozen; a correction has no floor or charge.
COMMENT ON COLUMN claim.stated_due IS 'The due a statement bound the claim to: the floored figure plus its late charge (null: n/a)';
