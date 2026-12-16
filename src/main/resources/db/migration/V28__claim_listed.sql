-- A claim's place in its person's list: claims are listed newest first by it, not by id, so a
-- claim moved to another person is listed as that person's newest claim, whatever its date. Every
-- claim added takes the next value; a moved claim takes the next value again.
CREATE SEQUENCE claim_listed_seq;
ALTER TABLE claim ADD COLUMN listed BIGINT;
UPDATE claim SET listed = id;
ALTER SEQUENCE claim_listed_seq RESTART WITH 1000000000;
ALTER TABLE claim ALTER COLUMN listed SET DEFAULT NEXT VALUE FOR claim_listed_seq;
ALTER TABLE claim ALTER COLUMN listed SET NOT NULL;
CREATE INDEX claim_listed ON claim (person_id, listed);
