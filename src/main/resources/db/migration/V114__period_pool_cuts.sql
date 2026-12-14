-- Closing (or soft-closing) a period also fixes every pool member's cut for it at that moment: what
-- the cuts were worked out from then (the pools, the people, the pot and the sheet's today), as JSON.
-- Reopening clears it, so the period's cuts are live again. Null while the period is open.
ALTER TABLE period ADD COLUMN pool_cuts CLOB;
