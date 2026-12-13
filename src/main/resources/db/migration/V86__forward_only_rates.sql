-- Forward-only rates. Every change that orders a claim against a rate takes the next value of
-- change_seq: a claim takes one when it is added (added_seq, by any path), and a rate saved with a
-- from-date on or after the sheet's today takes one when it is saved (saved_seq). Such a rate applies
-- only to claims whose added_seq is greater; a rate with no saved_seq applies to every claim.
CREATE SEQUENCE change_seq START WITH 1;
ALTER TABLE claim ADD COLUMN added_seq BIGINT DEFAULT NEXT VALUE FOR change_seq;
ALTER TABLE grade_rate ADD COLUMN saved_seq BIGINT;
ALTER TABLE grade_rate_version ADD COLUMN saved_seq BIGINT;
ALTER TABLE rate_history ADD COLUMN saved_seq BIGINT;
