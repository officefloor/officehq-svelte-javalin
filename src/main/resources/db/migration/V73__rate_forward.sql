-- A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
-- claims added after it was saved (by any path). Every claim and every forward-only rate version
-- takes a number from one sequence when it is added or saved: a claim added after a rate has a
-- greater number. A claim keeps its number when it is copied (a clone), so it stays "already on the
-- sheet" for the rates it was before. after_seq is NULL for a rate that applies to every claim.
CREATE SEQUENCE entry_seq START WITH 1;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR entry_seq NOT NULL;
ALTER TABLE rate ADD COLUMN after_seq BIGINT;
ALTER TABLE rate_version ADD COLUMN after_seq BIGINT;
