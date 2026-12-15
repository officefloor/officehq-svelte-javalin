-- Claims are listed newest first by when they arrived under their person: a claim added takes the
-- next value, and a claim reassigned to another person takes the next value again, so it is listed
-- as its new person's newest claim whatever its date.
CREATE SEQUENCE claim_listed_seq;
ALTER TABLE claim ADD COLUMN listed BIGINT;
UPDATE claim SET listed = id;
ALTER SEQUENCE claim_listed_seq RESTART WITH (SELECT COALESCE(MAX(id), 0) + 1 FROM claim);
ALTER TABLE claim ALTER COLUMN listed SET DEFAULT NEXT VALUE FOR claim_listed_seq;
ALTER TABLE claim ALTER COLUMN listed SET NOT NULL;
