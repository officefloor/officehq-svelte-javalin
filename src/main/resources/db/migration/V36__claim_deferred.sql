-- A deferred claim: an OPEN claim deferred to a date after the sheet's today. Until the sheet's today
-- reaches that date it counts in no total, is not overdue, cannot be settled and is left unbound by a
-- statement; from that day on it is an OPEN claim like any other. Null for a claim never deferred.
ALTER TABLE claim ADD COLUMN deferred_until DATE;
