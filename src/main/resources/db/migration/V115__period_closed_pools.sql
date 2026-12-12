-- Closing or soft-closing a period fixes every pool member's cut for it as it stood at that moment:
-- the pools as they stood then (JSON: the sheet's today, the pot, the pools and their members, and
-- the people with a hold in force), from which the per-period cuts are shown from then on. Null
-- while the period is open; reopening clears it, so its cuts are live again.
ALTER TABLE period ADD COLUMN closed_pools CHARACTER VARYING(10000000) NULL;
