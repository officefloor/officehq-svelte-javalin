-- A claim now belongs to the period whose dates contain its due-by (as fixed when the claim was
-- created; an edit, a re-date or a move to another person leaves it as it is), or to none: still
-- worked out, not stored. That period is the one shown on the claim, the one whose totals and
-- per-person figures it counts in, the one whose sequence numbers it, the one that takes it as a late
-- entry when soft-closed, and the one that, closed, refuses any change to it. Nothing stored changes.
SELECT 1;
