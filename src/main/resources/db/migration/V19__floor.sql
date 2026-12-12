-- The floor: a claim's live due is at least this figure (a due that is n/a stays n/a). Figures
-- already fixed (settled, bound by a statement, a closed period's total) are not touched by it.
ALTER TABLE sheet ADD COLUMN floor DECIMAL(14, 2) NOT NULL DEFAULT 1.00;
