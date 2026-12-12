-- The late percent: an overdue OPEN claim's due gains this percent of its figure (the bound figure
-- if a statement binds it, else the floored live figure) for every full 30 days it is overdue.
-- Never bound by a statement; frozen in when the claim is settled.
ALTER TABLE sheet ADD COLUMN late_pct DECIMAL(8, 2) NOT NULL DEFAULT 0.00;
