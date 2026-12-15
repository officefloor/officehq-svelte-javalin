-- The sheet's today when a transferred person arrived on it (their last transfer); null for anyone else.
ALTER TABLE person ADD COLUMN arrived_on DATE;
