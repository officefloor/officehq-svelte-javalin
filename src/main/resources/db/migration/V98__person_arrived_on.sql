-- The sheet's today on which a transferred person arrived; null for anyone not brought here by a transfer.
ALTER TABLE person ADD COLUMN arrived_on DATE;
