-- An OPEN claim may be deferred to a date after the sheet's today. Until the sheet's today reaches
-- that date the claim is deferred: it counts in no total, is not overdue, cannot be settled and is
-- left unbound by a statement. From that day on it is an OPEN claim like any other. Null: never deferred.
ALTER TABLE claim ADD COLUMN deferred_until DATE;
