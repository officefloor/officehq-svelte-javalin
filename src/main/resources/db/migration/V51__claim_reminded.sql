-- An OPEN or PENDING claim may be reminded once per sheet's today: the last sheet's today on which a
-- reminder was written for it. Null: never reminded.
ALTER TABLE claim ADD COLUMN reminded_on DATE;
