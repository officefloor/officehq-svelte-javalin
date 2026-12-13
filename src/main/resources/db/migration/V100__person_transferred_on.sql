-- The sheet's today on which a person arrived here by transfer: a steward may undo the transfer that day.
ALTER TABLE person ADD COLUMN transferred_on DATE;
