-- An OPEN claim deferred until a date after the sheet's today: until the sheet's today reaches that
-- date it counts in no total, is not overdue, cannot be settled and no statement binds it. Null: not
-- deferred. Cleared when the claim's status changes.
ALTER TABLE claim ADD COLUMN deferred_until DATE;
