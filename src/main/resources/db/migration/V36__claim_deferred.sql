-- An OPEN claim can be deferred until a date after the sheet's today (deferred_until; NULL when
-- never deferred). While the sheet's today is before that date the claim is deferred: it counts in
-- no total, is not overdue (no late charge), cannot be settled and a statement leaves it unbound.
-- From that day on it is an OPEN claim like any other.
ALTER TABLE claim ADD COLUMN deferred_until DATE;
