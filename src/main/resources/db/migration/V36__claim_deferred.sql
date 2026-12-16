-- A deferred claim: an OPEN claim deferred until a date after the sheet's today. Until the sheet's
-- today reaches it the claim counts in no total, is not overdue, cannot be settled and no statement
-- binds it; from that day on it is an OPEN claim like any other. NULL: never deferred.
ALTER TABLE claim ADD COLUMN deferred_until DATE;
