-- An OPEN claim can be deferred until a date after the sheet's today. While the sheet's today is before that
-- date the claim is deferred: it counts in no total, is not overdue, cannot be settled and a statement leaves
-- it unbound. From that day on it is an OPEN claim like any other. Null: never deferred.
ALTER TABLE claim ADD COLUMN deferred_until DATE;
