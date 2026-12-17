-- The sheet's today when the person's latest transfer brought them to this sheet; empty for anyone else.
ALTER TABLE person ADD COLUMN arrived_on DATE;
